# Contributing to TenantLedger

## Prerequisites

- JDK 21
- Docker (for local Postgres and for the Testcontainers integration tests)
- Node.js 20+ (for `admin-ui/`)
- Terraform 1.5+ (only for `infra/`)

## Local database

```bash
docker compose up -d
```

Runs Postgres 16 on `localhost:5432` (db `tenantledger`, migration owner `tl`/`tl`).
Flyway applies the schema; the app then connects as the non-superuser RLS role
`tenantledger_app` created by `V2__rls.sql`.

## Running tests

The integration tests spin up a throwaway Postgres 16 via Testcontainers, so
Docker must be running:

```bash
./gradlew test
```

Full verification (compile, unit + integration tests, and ktlint):

```bash
./gradlew clean build check test
```

## Formatting

Kotlin is formatted with ktlint and checked as part of `./gradlew check`:

```bash
./gradlew ktlintFormat   # auto-fix
./gradlew ktlintCheck    # verify
```

## Admin UI

```bash
cd admin-ui
npm ci
npm run build     # runs `tsc --noEmit` then `vite build`
npm run dev       # dev server on http://localhost:5173
```

## Terraform

`infra/` is plan-only in this repository. Never commit real secrets and never
run `terraform apply` without review:

```bash
cd infra
terraform init -backend=false
terraform validate
terraform fmt -check -recursive
```
