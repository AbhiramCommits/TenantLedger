-- TenantLedger core schema (V1)
--
-- NOTES FOR LATER STEPS:
--   * There are deliberately NO secondary indexes on ledger_entry in this migration
--     beyond its primary key. Step 5 (V4__indexes.sql) adds the B-tree indexes so the
--     benchmark harness can measure a real before/after difference against the same data.
--   * ledger_entry is range-partitioned by occurred_at (monthly partitions over a rolling
--     12-month window plus a DEFAULT partition). Postgres requires the partition key to be
--     part of every unique constraint, hence PRIMARY KEY (id, occurred_at).

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE tenant (
    id         uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    slug       text        NOT NULL UNIQUE,
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ledger_account (
    id         uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id  uuid        NOT NULL REFERENCES tenant (id),
    code       text        NOT NULL,
    currency   char(3)     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code)
);

CREATE TABLE ledger_entry (
    id            uuid        NOT NULL DEFAULT gen_random_uuid(),
    tenant_id     uuid        NOT NULL,
    account_id    uuid        NOT NULL,
    occurred_at   timestamptz NOT NULL,
    amount_minor  bigint      NOT NULL,
    direction     text        NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    external_ref  text,
    version       bigint      NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, occurred_at)
) PARTITION BY RANGE (occurred_at);

-- Create monthly partitions for a rolling 12-month window (current month + 11 forward)
-- and a catch-all DEFAULT partition for rows outside the window.
DO $$
DECLARE
    base_month date := date_trunc('month', now())::date;
    part_start date;
    part_end   date;
    part_name  text;
    i          int;
BEGIN
    FOR i IN 0..11 LOOP
        part_start := (base_month + (i || ' months')::interval)::date;
        part_end   := (base_month + ((i + 1) || ' months')::interval)::date;
        part_name  := 'ledger_entry_' || to_char(part_start, 'YYYY_MM');
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS %I PARTITION OF ledger_entry FOR VALUES FROM (%L) TO (%L)',
            part_name, part_start, part_end
        );
    END LOOP;
END
$$;

CREATE TABLE IF NOT EXISTS ledger_entry_default PARTITION OF ledger_entry DEFAULT;

CREATE TABLE idempotency_key (
    tenant_id     uuid        NOT NULL,
    key           text        NOT NULL,
    request_hash  text        NOT NULL,
    response_body jsonb       NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, key)
);

CREATE TABLE audit_event (
    id          bigserial   PRIMARY KEY,
    tenant_id   uuid,
    actor       text,
    action      text        NOT NULL,
    entity_type text        NOT NULL,
    entity_id   text,
    before_json jsonb,
    after_json  jsonb,
    at          timestamptz NOT NULL DEFAULT now()
);
