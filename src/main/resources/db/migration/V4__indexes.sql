-- Indexes added specifically to measure their impact (see bench/BenchmarkCli.kt).
--
-- These are the two B-tree indexes measured by the benchmark harness. They are
-- intentionally absent from V1 so that the benchmark can compare a PK-only
-- baseline against the indexed configuration on the same 2M-row dataset.
--
-- The benchmark drops and recreates these exact indexes with explicit DDL, so
-- config A (baseline) and config B (indexed) are reproducible from this file.

CREATE INDEX IF NOT EXISTS idx_ledger_entry_tenant_account_occurred
    ON ledger_entry (tenant_id, account_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_ledger_entry_tenant_external_ref
    ON ledger_entry (tenant_id, external_ref);
