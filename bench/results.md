# TenantLedger benchmark results

Generated at `2026-10-09T22:00:34.430954Z` against tenant `seed-tenant-1`
(400000 rows for the tenant, 2000002 rows total).

5 timed runs per query plus 1 discarded warmup.

| Query | Workload | Baseline p50 / p95 (ms) | Indexed p50 / p95 (ms) | Pruned p50 / p95 (ms) | Speedup (p95 base/indexed) | Partitions scanned (C) |
| --- | --- | --- | --- | --- | --- | --- |
| Q1 | tenant+account+date-range entry page (keyset, LIMIT 100) | 11.14 / 18.75 | 2.70 / 5.13 | 2.27 / 2.63 | 3.66x | 2 / 13 |
| Q2 | per-account monthly aggregation for one tenant (12 months) | 116.28 / 196.87 | 36.88 / 39.67 | 33.12 / 43.48 | 4.96x | 13 / 13 |
| Q3 | full-tenant reconciliation aggregation (all accounts, full range) | 128.49 / 137.87 | 156.18 / 175.59 | 170.83 / 190.05 | 0.79x | 13 / 13 |
| Q4 | point lookup by external_ref within a tenant | 78.77 / 92.87 | 0.95 / 4.16 | 0.53 / 1.12 | 22.32x | 13 / 13 |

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

