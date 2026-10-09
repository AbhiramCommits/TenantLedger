# TenantLedger

## What it does

TenantLedger is a multi-tenant SaaS ledger and billing service. Financial-institution
tenants push transaction/ledger records into a shared platform over an HTTP API, query them
back under strict row-level tenant isolation, and a nightly batch reconciliation job rolls
millions of rows up into per-tenant, per-account, per-day balance summaries. Writes are
idempotent and protected by optimistic locking, and every mutation lands in an append-only
audit trail. The repository also ships a measured benchmark that proves the indexing and
partitioning design decisions against a real 2,000,000-row dataset.

## Architecture

```mermaid
flowchart LR
    UI["Admin UI<br/>Vite + TypeScript"] -->|"X-Tenant-Slug"| LB["AWS ALB<br/>/actuator/health"]
    Client["Tenant integration"] -->|"push / query"| LB
    LB --> SVC["Spring Boot service<br/>(ECS Fargate)"]
    SVC --> FILTER["TenantFilter<br/>slug -> tenant id"]
    FILTER --> LEDGER["LedgerService<br/>idempotency + optimistic lock"]
    FILTER --> RECON["ReconciliationService<br/>monthly chunked rollups"]
    LEDGER --> DS["TenantAwareDataSource<br/>SET app.tenant_id per connection"]
    RECON --> DS
    DS --> PG[("Postgres 16<br/>partitioned ledger_entry + RLS")]
    LEDGER --> AUD[("audit_event<br/>append-only")]
    RECON --> DBAL[("daily_balance rollups")]
    SCHED["@Scheduled nightly job"] --> RECON
    SVC -.->|"DB_URL / DB_USER / DB_PASSWORD<br/>FLYWAY_USER / FLYWAY_PASSWORD"| SSM["SSM Parameter Store"]
    PG -.-> RDS[("RDS Postgres")]
```

Request path: `TenantFilter` resolves the `X-Tenant-Slug` header to a tenant id and installs
it in a thread-local `TenantContext`. Every repository query then carries an explicit
`tenant_id = ?` predicate sourced from that context (never from the request body). The
`TenantAwareDataSource` additionally issues `SET app.tenant_id = ...` on every connection
checkout, and Postgres RLS policies on `ledger_entry`, `ledger_account`, `audit_event`,
`idempotency_key`, `daily_balance` and `reconciliation_run` compare `tenant_id` against that
GUC. The app connects as a dedicated non-superuser role (`tenantledger_app`) so RLS is
actually enforced.

Reconciliation path: `ReconciliationService.reconcile` aggregates `ledger_entry` per
`(tenant, account, UTC day)` and upserts into `daily_balance` with `ON CONFLICT DO UPDATE`.
Work is chunked by calendar month (aligned with partition boundaries) so each statement reads
a single partition and memory stays flat; the run metadata (rows scanned, duration, status)
is persisted in `reconciliation_run` and exposed for the UI to poll. A separate control-total
query detects accounts whose rollup disagrees with a recomputation from `ledger_entry`.

Admin UI: a small Vite/TypeScript SPA (`admin-ui/`) with a tenant switcher (sets the
`X-Tenant-Slug` header), a cursor-paginated ledger entry table with a date-range filter, a
"Run reconciliation" button that polls run status, and an audit-trail viewer.

AWS topology (`infra/`): ALB -> ECS Fargate service -> RDS Postgres, with security groups
that allow 5432 only from the task SG and 8080 only from the ALB SG, and credentials in SSM
Parameter Store (`SecureString` for passwords). The Terraform is plan-only.

## How to run

Prerequisites: JDK 21, Docker, Node.js 20+, Terraform 1.5+. Make sure nothing else is bound
to port 5432 (stop a local `postgresql` service if you have one).

```bash
# 1. Local Postgres 16 (db tenantledger, migration owner tl/tl)
docker compose up -d

# 2. Run the service (Flyway migrates, then the runtime pool uses tenantledger_app)
./gradlew bootRun
curl localhost:8080/actuator/health        # {"status":"UP",...}

# 3. Seed 2,000,000 synthetic entries (~12s) and reconcile the full range
./gradlew seed --args="--tenants=5 --entries=2000000 --fresh"
./gradlew reconcile

# 4. Benchmark index / partition-pruning impact (runs + regenerates bench/results.*)
./gradlew bench --args="--runs=5"

# 5. Tests, admin UI, infra validation
./gradlew test
cd admin-ui && npm ci && npm run dev        # http://localhost:5173
cd ../infra && terraform init -backend=false && terraform validate && terraform fmt -check
```

### Copy-pasteable API examples

Create a tenant (no tenant header required):

```bash
curl -s -X POST localhost:8080/api/v1/tenants \
  -H 'Content-Type: application/json' \
  -d '{"slug":"acme","name":"Acme Corp"}'
```

Create an account for that tenant (tenant-scoped via header):

```bash
curl -s -X POST localhost:8080/api/v1/accounts \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -d '{"code":"CASH","currency":"USD"}'
```

Ingest an entry idempotently:

```bash
curl -s -i -X POST localhost:8080/api/v1/ledger/entries \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -H 'Idempotency-Key: demo-1' -H 'X-Actor: alice' \
  -d '{"accountCode":"CASH","occurredAt":"2026-05-10T12:00:00Z","amountMinor":12345,"direction":"DEBIT","externalRef":"inv-100"}'
# HTTP/1.1 201  (first call)
```

Replay the exact same request — same body, `Idempotency-Replayed: true`, no duplicate row:

```bash
curl -s -i -X POST localhost:8080/api/v1/ledger/entries \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"accountCode":"CASH","occurredAt":"2026-05-10T12:00:00Z","amountMinor":12345,"direction":"DEBIT","externalRef":"inv-100"}'
# HTTP/1.1 200
# Idempotency-Replayed: true
```

Reuse the key with a different body -> `409`:

```bash
curl -s -X POST localhost:8080/api/v1/ledger/entries \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"accountCode":"CASH","occurredAt":"2026-05-10T12:00:00Z","amountMinor":99999,"direction":"DEBIT","externalRef":"inv-100"}'
# {"type":"about:blank","title":"Conflict","status":409,
#  "detail":"Idempotency-Key 'demo-1' was already used with a different request body"}
```

Correct an entry with optimistic locking (stale version -> `409`):

```bash
ENTRY_ID=<id from the create response>
curl -s -X PUT localhost:8080/api/v1/ledger/entries/$ENTRY_ID \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -d '{"amountMinor":22222,"direction":"DEBIT","externalRef":"inv-100","version":0}'
# {"...","version":1}
curl -s -X PUT localhost:8080/api/v1/ledger/entries/$ENTRY_ID \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -d '{"amountMinor":33333,"direction":"DEBIT","externalRef":"inv-100","version":0}'
# {"type":"about:blank","title":"Conflict","status":409,
#  "detail":"Version conflict updating entry ...: expected version 0 but current is 1"}
```

Query a keyset page and read the audit trail:

```bash
curl -s "localhost:8080/api/v1/ledger/entries?accountCode=CASH&from=2026-01-01T00:00:00Z&to=2026-12-31T00:00:00Z&limit=25" \
  -H 'X-Tenant-Slug: acme'
curl -s "localhost:8080/api/v1/audit?entityId=$ENTRY_ID&limit=10" -H 'X-Tenant-Slug: acme'
```

Run reconciliation asynchronously and poll it:

```bash
curl -s -X POST localhost:8080/api/v1/reconciliation/runs \
  -H 'Content-Type: application/json' -H 'X-Tenant-Slug: acme' \
  -d '{"from":"2026-10-01T00:00:00Z","to":"2027-10-01T00:00:00Z"}'
curl -s localhost:8080/api/v1/reconciliation/runs/<run-id> -H 'X-Tenant-Slug: acme'
```

## Design decisions & trade-offs

### 1. Dual-layer tenant isolation (query predicate + Postgres RLS)

- **Decision**: enforce `tenant_id = ?` in every repository query *and* enable Postgres RLS
  policies keyed on a per-connection `app.tenant_id` GUC, connecting as a non-superuser role.
- **Why**: the predicate layer is fast and explicit; RLS is a defence-in-depth backstop that
  still contains a bug in application code. A raw `SELECT` with no tenant predicate returns
  zero rows for the wrong tenant (proven in `IsolationTest`).
- **Alternative rejected**: schema-per-tenant or database-per-tenant. They give the strongest
  isolation but multiply migrations/connections, make cross-tenant operational queries and
  the shared reconciler harder, and cap how many tenants one database can host.
- **Cost**: every request needs the tenant header and a per-connection GUC set; the app role
  needs explicit grants (handled in `V2__rls.sql`); superusers/owners bypass RLS, so tests
  must connect as the app role to prove isolation.

### 2. Monthly range partitioning on `occurred_at`

- **Decision**: `ledger_entry` is `PARTITION BY RANGE (occurred_at)` with monthly partitions
  over a rolling 12-month window plus a DEFAULT partition; PK is `(id, occurred_at)`.
- **Why**: time-bounded queries and reconciliation chunks prune to one partition, and data
  ages out by dropping a partition instead of `DELETE`. The benchmark shows Q1 scanning only
  `2/13` partitions.
- **Alternative rejected**: a single big table (no pruning, expensive vacuum/archival) or
  hash partitioning on `tenant_id` (no time pruning and uneven per-tenant volume).
- **Cost**: the partition key must be part of every unique constraint; moving a row's
  `occurred_at` is a partition move (corrections therefore keep `occurred_at` fixed).

### 3. Optimistic locking (version column) vs pessimistic locks

- **Decision**: `UPDATE ... SET version = version + 1 WHERE id = ? AND tenant_id = ? AND version = ?`;
  zero rows affected means a conflict (`409` with the current version).
- **Why**: corrections are rare and short; optimistic locking avoids holding row locks across
  a request and scales under read load. `OptimisticLockingTest` fires two concurrent updates
  and observes exactly one success and one `409`.
- **Alternative rejected**: `SELECT ... FOR UPDATE`. It serializes writers, risks lock waits
  on hot accounts, and needs the lock held for the whole read-modify-write.
- **Cost**: clients must handle `409` and retry with the fresh version.

### 4. Idempotency keys with request-hash matching

- **Decision**: require an `Idempotency-Key`, store a SHA-256 of the canonical request body
  with the response; a replay with the same hash returns the stored response (`200`,
  `Idempotency-Replayed: true`), a different body returns `409`.
- **Why**: it makes network retries safe without needing a natural key for every entry, and
  it surfaces accidental key reuse instead of silently corrupting data.
- **Alternative rejected**: natural-key dedupe (e.g. unique `external_ref`) ties the API to
  the tenant's identifier scheme and cannot cover batches or entries without a natural key.
- **Cost**: an extra row + lookup per write and a `(tenant_id, key)` primary key.

### 5. Keyset pagination vs OFFSET

- **Decision**: pages are ordered by `(occurred_at, id)` and the cursor encodes the last
  tuple (`WHERE (occurred_at, id) > (?, ?)`).
- **Why**: `OFFSET` re-scans and re-discards all preceding rows, so deep pages degrade
  linearly; keyset paging is O(page size) and stable under concurrent inserts.
- **Alternative rejected**: `OFFSET/LIMIT`. Simple, but unusable at ledger scale.
- **Cost**: cursors are opaque and you cannot jump to an arbitrary page (the UI uses a
  previous/next stack).

### 6. Append-only audit table vs triggers/CDC

- **Decision**: application code writes `audit_event` rows (actor, action, before/after JSON)
  inside the same transaction as the mutation.
- **Why**: explicit, testable deltas with actor context from the request, and no hidden
  database magic. `AuditTrailTest` asserts the create+update pair and their deltas.
- **Alternative rejected**: Postgres triggers (hard to capture the actor; adds hidden latency
  to every write) or logical-replication CDC (extra infrastructure, eventual, no actor).
- **Cost**: audit writes share the mutation transaction, so they add rows and WAL volume.

### 7. JDBC + explicit SQL vs JPA/Hibernate

- **Decision**: `spring-boot-starter-jdbc` with hand-written SQL for ingest, bulk insert,
  keyset paging and aggregation.
- **Why**: reconciliation is a set-based SQL problem (`GROUP BY` + `ON CONFLICT`); explicit
  SQL keeps the hot paths predictable and lets bulk paths use `batchUpdate`/COPY discipline.
- **Alternative rejected**: JPA/Hibernate. Its identity/`save` model is a poor fit for
  partition keys and bulk rollups, and hides the SQL the benchmark needs to reason about.
- **Cost**: more boilerplate and manual mapping of rows to Kotlin data classes.

## Results

All figures below were produced by running the code in this repository. Raw evidence lives in
`bench/results.json`, `bench/results.md`, `bench/seed-output.txt`, `bench/reconcile-output.txt`,
`bench/plans/` and the JUnit report under `build/test-results/`.

### Seed throughput

Command: `./gradlew seed --args="--tenants=5 --entries=2000000 --fresh"`

- Rows seeded: **2,000,000** across 5 tenants (400,000 each) and 5 accounts per tenant.
- Wall clock: **12,812 ms** -> **156,103 rows/sec** (`bench/seed-output.txt`).

### Reconciliation

Command: `./gradlew reconcile` over `[2026-10-01, 2027-10-01)` (`bench/reconcile-output.txt`):

- Rows scanned: **400,000 per tenant**, **2,000,000 total**.
- Wall clock: **1,372 ms** for the first tenant (cold cache), **616-797 ms** for the rest.
- `daily_balance` rows produced: **1,825 per tenant**, **9,125 total**.
- Discrepancies: **0**. The `ReconciliationTest` suite additionally verifies an injected
  imbalance is reported.

### Benchmark: index and partition-pruning impact

Command: `./gradlew bench --args="--runs=5"`, 5 timed runs per query plus 2 discarded
warmups, against tenant `seed-tenant-1` (400,000 rows; 2,000,002 rows total in the cluster).
Config A is PK-only (indexes dropped), B adds `(tenant_id, account_id, occurred_at DESC)` and
`(tenant_id, external_ref)`, and C re-runs B with pruning captured. Speedup is
baseline-p95 / indexed-p95.

| Query | Workload | Baseline p50 / p95 (ms) | Indexed p50 / p95 (ms) | Pruned p50 / p95 (ms) | Speedup (p95) | Partitions scanned (C) |
| --- | --- | --- | --- | --- | --- | --- |
| Q1 | tenant+account+date-range entry page (keyset) | 8.07 / 8.61 | 0.69 / 0.89 | 0.68 / 0.70 | **9.64x** | 2 / 13 |
| Q2 | per-account monthly aggregation (12 months) | 78.72 / 92.04 | 25.80 / 27.17 | 25.37 / 25.65 | **3.39x** | 13 / 13 |
| Q3 | full-tenant reconciliation aggregation | 250.54 / 298.13 | 109.41 / 109.95 | 145.15 / 174.90 | **2.71x** | 13 / 13 |
| Q4 | point lookup by `external_ref` within a tenant | 63.36 / 71.76 | 0.71 / 0.76 | 0.89 / 0.92 | **93.95x** | 13 / 13 |

Partition-pruning evidence (Q1 indexed, `bench/plans/q1_indexed.txt`) — only the October 2026
partition and the DEFAULT partition are touched, so 11 of the 13 partitions are pruned even
though the query spans the parent table:

```text
Limit
  ->  Incremental Sort
        ->  Merge Append
              ->  Index Scan Backward using ..._tenant_id_account_id_occurred_at_idx
                    on ledger_entry_2026_10 e_1
                    Index Cond: ((tenant_id = '...'::uuid) AND (account_id = '...'::uuid)
                                AND (occurred_at >= '...' ) AND (occurred_at < '...' ))
              ->  Index Scan Backward using ..._tenant_id_account_id_occurred_at_idx
                    on ledger_entry_default e_2
```

`bench/plans/q4_indexed.txt` shows the point lookup resolved by a single
`Index Scan using ledger_entry_2026_10_tenant_id_external_ref_idx`, versus a full scan in
`bench/plans/q4_baseline.txt`.

### Tests

`./gradlew clean build check test` -> **13 tests, 0 failures, 0 skipped** across
`IsolationTest` (5), `IdempotencyTest` (3), `ReconciliationTest` (3), `OptimisticLockingTest`
(1) and `AuditTrailTest` (1). ktlint is wired into `check`.

### CI jobs

`.github/workflows/ci.yml` runs four jobs on push and pull request: **backend**
(`./gradlew build test`), **admin-ui** (`npm ci && npm run build`), **terraform**
(`init -backend=false`, `validate`, `fmt -check`), and **docker** (`docker build .`).

## Limitations & next steps

- Partition maintenance is static: `V1__core_schema.sql` creates a 12-month window. Production
  needs a scheduler to create future partitions and detach/drop old ones.
- The runtime RLS role password is a fixed local/dev value in `V2__rls.sql`; production should
  rotate it and source it from SSM/Secrets Manager.
- Reconciliation is chunked monthly and runs per tenant; a cross-tenant orchestrator with
  backoff, retries and dead-lettering is not implemented. The `@Scheduled` entry point is
  disabled by default (`RECONCILE_SCHEDULED_ENABLED=true` to enable).
- Idempotency-key retention/cleanup and an idempotency race under simultaneous identical
  requests are not handled (the sequential replay path is).
- `infra/` is plan-only. Before any apply, add a remote backend, tighten IAM, enable RDS
  encryption/multi-AZ/backups, terminate TLS at the ALB, and run migrations as a one-off task.
- The admin UI is a development tool: no auth, no CSRF protection, and it assumes the API is
  reachable at `http://localhost:8080`.
