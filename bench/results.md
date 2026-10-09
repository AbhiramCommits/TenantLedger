# TenantLedger benchmark results

Generated at `2026-10-09T22:08:41.958417Z` against tenant `seed-tenant-1`
(400000 rows for the tenant, 2000002 rows total).

5 timed runs per query plus 2 discarded warmups.

| Query | Workload | Baseline p50 / p95 (ms) | Indexed p50 / p95 (ms) | Pruned p50 / p95 (ms) | Speedup (p95 base/indexed) | Partitions scanned (C) |
| --- | --- | --- | --- | --- | --- | --- |
| Q1 | tenant+account+date-range entry page (keyset, LIMIT 100) | 8.07 / 8.61 | 0.69 / 0.89 | 0.68 / 0.70 | 9.64x | 2 / 13 |
| Q2 | per-account monthly aggregation for one tenant (12 months) | 78.72 / 92.04 | 25.80 / 27.17 | 25.37 / 25.65 | 3.39x | 13 / 13 |
| Q3 | full-tenant reconciliation aggregation (all accounts, full range) | 250.54 / 298.13 | 109.41 / 109.95 | 145.15 / 174.90 | 2.71x | 13 / 13 |
| Q4 | point lookup by external_ref within a tenant | 63.36 / 71.76 | 0.71 / 0.76 | 0.89 / 0.92 | 93.95x | 13 / 13 |

## Partition pruning (config C)

`ledger_entry` has 13 partitions (12 monthly + DEFAULT). Config C runs the same queries as config B but with values inlined so the planner prunes at plan time; the number of partitions actually scanned is shown above and in the EXPLAIN plans.

EXPLAIN plans saved to:

- `bench/plans/q1_baseline.txt`
- `bench/plans/q1_indexed.txt`
- `bench/plans/q2_baseline.txt`
- `bench/plans/q2_indexed.txt`
- `bench/plans/q3_baseline.txt`
- `bench/plans/q3_indexed.txt`
- `bench/plans/q4_baseline.txt`
- `bench/plans/q4_indexed.txt`

