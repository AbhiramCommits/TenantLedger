-- TenantLedger row-level security (V2)
--
-- Dual-layer isolation:
--   Layer 1 (application): every repository query carries an explicit
--     "tenant_id = :tenantId" predicate sourced from TenantContext.
--   Layer 2 (database): RLS policies below compare tenant_id against the
--     per-transaction GUC app.tenant_id, which TenantAwareDataSource sets on
--     every connection checkout.
--
-- The application connects as a dedicated, NON-superuser role (tenantledger_app)
-- so that RLS is actually enforced; the migration owner (tl locally, the
-- Testcontainers superuser in tests) creates the role and grants privileges.
-- FORCE ROW LEVEL SECURITY also protects against the owner role being used.

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tenantledger_app') THEN
        CREATE ROLE tenantledger_app
            LOGIN
            PASSWORD 'tenantledger_app'
            NOSUPERUSER
            NOCREATEDB
            NOCREATEROLE
            NOBYPASSRLS;
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO tenantledger_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO tenantledger_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO tenantledger_app;

-- Tables created by later migrations (V3+) are owned by the migration role;
-- grant the app role DML on them automatically.
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO tenantledger_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO tenantledger_app;

-- ledger_entry (partitioned parent; parent policies apply to parent queries)
ALTER TABLE ledger_entry ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger_entry FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON ledger_entry
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);

-- ledger_account
ALTER TABLE ledger_account ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger_account FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON ledger_account
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);

-- audit_event
ALTER TABLE audit_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON audit_event
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);

-- idempotency_key (tenant-scoped too, for defence in depth)
ALTER TABLE idempotency_key ENABLE ROW LEVEL SECURITY;
ALTER TABLE idempotency_key FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation_policy ON idempotency_key
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::uuid);
