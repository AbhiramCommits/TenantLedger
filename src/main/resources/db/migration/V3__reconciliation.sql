-- Reconciliation rollups (V3)
--
-- daily_balance holds one row per (tenant, account, UTC day) produced by the
-- nightly reconciliation job. Reconciliation is restartable: the job upserts
-- with ON CONFLICT DO UPDATE, so re-running over the same range is idempotent.
--
-- reconciliation_run stores run metadata so the admin UI can poll progress.

CREATE TABLE daily_balance (
    tenant_id           uuid        NOT NULL,
    account_id          uuid        NOT NULL,
    day                 date        NOT NULL,
    debit_total_minor   bigint      NOT NULL DEFAULT 0,
    credit_total_minor  bigint      NOT NULL DEFAULT 0,
    net_minor           bigint      NOT NULL DEFAULT 0,
    entry_count         bigint      NOT NULL DEFAULT 0,
    updated_at          timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, account_id, day)
);

CREATE INDEX daily_balance_day_idx ON daily_balance (day);

CREATE TABLE reconciliation_run (
    id                 uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          uuid        NOT NULL,
    status             text        NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    range_from         timestamptz NOT NULL,
    range_to           timestamptz NOT NULL,
    rows_scanned       bigint      NOT NULL DEFAULT 0,
    chunks_processed   integer     NOT NULL DEFAULT 0,
    duration_ms        bigint      NOT NULL DEFAULT 0,
    daily_balance_rows bigint      NOT NULL DEFAULT 0,
    discrepancy_count  integer     NOT NULL DEFAULT 0,
    started_at         timestamptz NOT NULL DEFAULT now(),
    finished_at        timestamptz,
    error              text
);

CREATE INDEX reconciliation_run_tenant_idx ON reconciliation_run (tenant_id, started_at DESC);

-- Row-level security for the new tenant-scoped tables.
ALTER TABLE daily_balance ENABLE ROW LEVEL SECURITY;
ALTER TABLE daily_balance FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON daily_balance
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);

ALTER TABLE reconciliation_run ENABLE ROW LEVEL SECURITY;
ALTER TABLE reconciliation_run FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON reconciliation_run
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);
