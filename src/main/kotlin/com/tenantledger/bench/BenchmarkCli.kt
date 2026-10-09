package com.tenantledger.bench

import com.fasterxml.jackson.databind.ObjectMapper
import com.tenantledger.tenant.Tenant
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowCallbackHandler
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Paths
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import kotlin.math.ceil
import kotlin.system.exitProcess

/**
 * Benchmark harness. Run with:
 *   ./gradlew bench --args="--runs=5"
 *
 * Measures p50/p95 latency for four workloads against the seeded dataset in
 * three configurations:
 *   A) baseline   - primary key only (indexes dropped)
 *   B) indexed    - + (tenant_id, account_id, occurred_at DESC) and (tenant_id, external_ref)
 *   C) pruned     - same indexes, partition pruning captured via EXPLAIN (ANALYZE, BUFFERS)
 *
 * Writes bench/results.json, bench/results.md and EXPLAIN plans under bench/plans/.
 */
@Component
@Profile("bench")
class BenchmarkCli(
    private val jdbc: JdbcTemplate,
    private val tenantRepository: TenantRepository,
    private val objectMapper: ObjectMapper,
    @Value("\${spring.flyway.url}") private val ownerUrl: String,
    @Value("\${spring.flyway.user}") private val ownerUser: String,
    @Value("\${spring.flyway.password}") private val ownerPassword: String,
) : ApplicationRunner {
    /** Owner connection (superuser) used for DDL and dataset-wide counts, which bypass RLS. */
    private val ownerJdbc: JdbcTemplate by lazy {
        JdbcTemplate(DriverManagerDataSource(ownerUrl, ownerUser, ownerPassword))
    }

    override fun run(args: ApplicationArguments) {
        val runs = args.getOptionValues("runs")?.firstOrNull()?.toInt() ?: 5
        val benchDir = Paths.get("bench")
        val plansDir = benchDir.resolve("plans")
        Files.createDirectories(plansDir)

        val target = resolveTarget()
        TenantContext.set(target.tenantId)

        val totalRows = ownerJdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long::class.java) ?: 0L
        val tenantRows =
            jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entry WHERE tenant_id = ?",
                Long::class.java,
                target.tenantId,
            ) ?: 0L

        val queries = buildQueries(target)
        println(
            "Benchmarking tenant=${target.slug} tenantRows=$tenantRows totalRows=$totalRows " +
                "account=${target.accountId} runs=$runs (+1 warmup)",
        )

        // A) baseline: drop the measured indexes.
        setIndexes(create = false)
        val baseline = LinkedHashMap<String, List<Double>>()
        queries.forEach { spec ->
            baseline[spec.id] = measure(spec, runs)
            Files.writeString(plansDir.resolve("${spec.id.lowercase()}_baseline.txt"), explain(spec))
            println("A baseline ${spec.id}: ${format(baseline.getValue(spec.id))}")
        }

        // B) indexed: recreate the exact indexes from V4__indexes.sql.
        setIndexes(create = true)
        val indexed = LinkedHashMap<String, List<Double>>()
        queries.forEach { spec ->
            indexed[spec.id] = measure(spec, runs)
            println("B indexed  ${spec.id}: ${format(indexed.getValue(spec.id))}")
        }

        // C) pruned: same indexes, capture plans that show partition pruning.
        val totalPartitions =
            jdbc.queryForObject(
                "SELECT count(*) FROM pg_inherits WHERE inhparent = 'ledger_entry'::regclass",
                Int::class.java,
            ) ?: 0
        val pruned = LinkedHashMap<String, List<Double>>()
        val scannedPartitions = LinkedHashMap<String, Int>()
        queries.forEach { spec ->
            pruned[spec.id] = measure(spec, runs)
            val plan = explain(spec)
            Files.writeString(plansDir.resolve("${spec.id.lowercase()}_indexed.txt"), plan)
            val scanned = PARTITION_REGEX.findAll(plan).map { it.groupValues[1] }.toSet()
            scannedPartitions[spec.id] = scanned.size
            println(
                "C pruned   ${spec.id}: ${format(pruned.getValue(spec.id))} " +
                    "partitionsScanned=${scanned.size}/$totalPartitions ${scanned.sorted()}",
            )
        }

        val queryResults =
            queries.map { spec ->
                val base = latency(baseline.getValue(spec.id))
                val idx = latency(indexed.getValue(spec.id))
                val prn = latency(pruned.getValue(spec.id))
                val scanned = scannedPartitions.getValue(spec.id)
                QueryResult(
                    id = spec.id,
                    description = spec.description,
                    baseline = base,
                    indexed = idx,
                    partitionPruned = prn,
                    speedupP95 = if (idx.p95Ms > 0) base.p95Ms / idx.p95Ms else 0.0,
                    partitionsScanned = scanned,
                    partitionsPruned = totalPartitions - scanned,
                )
            }

        val results =
            BenchResults(
                generatedAt = Instant.now().toString(),
                runs = runs,
                warmupsPerQuery = WARMUPS,
                dataset =
                    DatasetInfo(
                        tenantSlug = target.slug,
                        tenantRows = tenantRows,
                        totalRows = totalRows,
                        accountId = target.accountId.toString(),
                        rangeFrom = target.fullFrom.toString(),
                        rangeTo = target.fullTo.toString(),
                    ),
                queries = queryResults,
                totalPartitions = totalPartitions,
                planFiles =
                    queries.flatMap {
                        listOf("bench/plans/${it.id.lowercase()}_baseline.txt", "bench/plans/${it.id.lowercase()}_indexed.txt")
                    },
            )

        Files.writeString(benchDir.resolve("results.json"), objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(results))
        Files.writeString(benchDir.resolve("results.md"), renderMarkdown(results))
        println("Wrote bench/results.json, bench/results.md and ${results.planFiles.size} EXPLAIN plans")
        System.out.flush()
        exitProcess(0)
    }

    // ---- dataset / query setup -------------------------------------------------

    private fun resolveTarget(): Target {
        val tenant: Tenant =
            tenantRepository.findBySlug("seed-tenant-1")
                ?: tenantRepository.findAll().maxByOrNull { tenantRowCount(it.id) }
                ?: error("No tenants found; run ./gradlew seed first")

        // Set the tenant context before any RLS-protected ledger_entry query.
        TenantContext.set(tenant.id)

        val accountId =
            jdbc.queryForObject(
                """
                SELECT account_id FROM ledger_entry
                 WHERE tenant_id = ?
                 GROUP BY account_id
                 ORDER BY count(*) DESC
                 LIMIT 1
                """.trimIndent(),
                UUID::class.java,
                tenant.id,
            ) ?: error("Tenant ${tenant.slug} has no ledger entries")

        val minAt =
            jdbc
                .queryForObject(
                    "SELECT min(occurred_at) FROM ledger_entry WHERE tenant_id = ?",
                    Timestamp::class.java,
                    tenant.id,
                ).toInstant()
        val maxAt =
            jdbc
                .queryForObject(
                    "SELECT max(occurred_at) FROM ledger_entry WHERE tenant_id = ?",
                    Timestamp::class.java,
                    tenant.id,
                ).toInstant()
        val externalRef =
            jdbc.queryForObject(
                "SELECT external_ref FROM ledger_entry WHERE tenant_id = ? AND external_ref IS NOT NULL LIMIT 1",
                String::class.java,
                tenant.id,
            ) ?: error("Tenant ${tenant.slug} has no external_ref values")

        return Target(
            tenantId = tenant.id,
            slug = tenant.slug,
            accountId = accountId,
            externalRef = externalRef,
            fullFrom = minAt,
            fullTo = maxAt.plusSeconds(1),
            pageFrom = minAt,
            pageTo = minAt.atZone(java.time.ZoneOffset.UTC).plusMonths(1).toInstant(),
        )
    }

    private fun tenantRowCount(tenantId: UUID): Long =
        ownerJdbc.queryForObject(
            "SELECT count(*) FROM ledger_entry WHERE tenant_id = ?",
            Long::class.java,
            tenantId,
        ) ?: 0L

    private fun buildQueries(t: Target): List<QuerySpec> =
        listOf(
            QuerySpec(
                id = "Q1",
                description = "tenant+account+date-range entry page (keyset, LIMIT 100)",
                sql =
                    """
                    SELECT e.id, e.account_id, e.occurred_at, e.amount_minor, e.direction, e.external_ref, e.version
                      FROM ledger_entry e
                     WHERE e.tenant_id = ? AND e.account_id = ?
                       AND e.occurred_at >= ? AND e.occurred_at < ?
                     ORDER BY e.occurred_at, e.id
                     LIMIT 100
                    """.trimIndent(),
                args = arrayOf(t.tenantId, t.accountId, Timestamp.from(t.pageFrom), Timestamp.from(t.pageTo)),
            ),
            QuerySpec(
                id = "Q2",
                description = "per-account monthly aggregation for one tenant (12 months)",
                sql =
                    """
                    SELECT date_trunc('month', occurred_at) AS month, direction, sum(amount_minor) AS total
                      FROM ledger_entry
                     WHERE tenant_id = ? AND account_id = ?
                       AND occurred_at >= ? AND occurred_at < ?
                     GROUP BY 1, 2
                    """.trimIndent(),
                args = arrayOf(t.tenantId, t.accountId, Timestamp.from(t.fullFrom), Timestamp.from(t.fullTo)),
            ),
            QuerySpec(
                id = "Q3",
                description = "full-tenant reconciliation aggregation (all accounts, full range)",
                sql =
                    """
                    SELECT account_id,
                           (occurred_at AT TIME ZONE 'UTC')::date AS day,
                           sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END) AS net,
                           count(*) AS entries
                      FROM ledger_entry
                     WHERE tenant_id = ? AND occurred_at >= ? AND occurred_at < ?
                     GROUP BY account_id, (occurred_at AT TIME ZONE 'UTC')::date
                    """.trimIndent(),
                args = arrayOf(t.tenantId, Timestamp.from(t.fullFrom), Timestamp.from(t.fullTo)),
            ),
            QuerySpec(
                id = "Q4",
                description = "point lookup by external_ref within a tenant",
                sql =
                    """
                    SELECT id, tenant_id, account_id, occurred_at, amount_minor, direction, external_ref, version, created_at
                      FROM ledger_entry
                     WHERE tenant_id = ? AND external_ref = ?
                    """.trimIndent(),
                args = arrayOf(t.tenantId, t.externalRef),
            ),
        )

    // ---- measurement -----------------------------------------------------------

    private fun measure(
        spec: QuerySpec,
        runs: Int,
    ): List<Double> {
        repeat(WARMUPS) { runQuery(spec) } // warmups, discarded
        val samples = ArrayList<Double>(runs)
        repeat(runs) { samples.add(runQuery(spec) / 1_000_000.0) }
        return samples
    }

    /**
     * Values are inlined (the same SQL used for EXPLAIN). With bind parameters
     * PostgreSQL switches to a generic plan part-way through the run, which makes
     * repeated timings non-deterministic; inlining keeps each measured execution
     * on the exact plan we document.
     */
    private fun runQuery(spec: QuerySpec): Long {
        val sql = literalize(spec.sql, spec.args)
        val start = System.nanoTime()
        jdbc.query(sql, RowCallbackHandler { rs -> rs.getObject(1) })
        return System.nanoTime() - start
    }

    private fun explain(spec: QuerySpec): String =
        jdbc
            .queryForList("EXPLAIN (ANALYZE, BUFFERS) ${literalize(spec.sql, spec.args)}")
            .joinToString("\n") { it.values.first().toString() }

    private fun literalize(
        sql: String,
        args: Array<Any?>,
    ): String {
        val sb = StringBuilder(sql.length + 64)
        var index = 0
        for (ch in sql) {
            if (ch == '?') {
                sb.append(toLiteral(args[index++]))
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun toLiteral(value: Any?): String =
        when (value) {
            null -> "NULL"
            is UUID -> "'$value'::uuid"
            is Timestamp -> "'${value.toInstant()}'::timestamptz"
            is String -> "'${value.replace("'", "''")}'"
            is Number -> value.toString()
            else -> "'${value.toString().replace("'", "''")}'"
        }

    private fun latency(samples: List<Double>): Latency {
        val sorted = samples.sorted()
        return Latency(p50Ms = percentile(sorted, 50.0), p95Ms = percentile(sorted, 95.0))
    }

    private fun percentile(
        sorted: List<Double>,
        percentile: Double,
    ): Double {
        if (sorted.isEmpty()) return 0.0
        val rank = ceil(percentile / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun format(samples: List<Double>): String {
        val l = latency(samples)
        return "p50=%.2fms p95=%.2fms".format(l.p50Ms, l.p95Ms)
    }

    // ---- index management ------------------------------------------------------

    private fun setIndexes(create: Boolean) {
        ownerJdbc.execute(DROP_ACCOUNT_INDEX)
        ownerJdbc.execute(DROP_REF_INDEX)
        if (create) {
            ownerJdbc.execute(CREATE_ACCOUNT_INDEX)
            ownerJdbc.execute(CREATE_REF_INDEX)
            // Refresh planner statistics so the newly created indexes are costed correctly.
            ownerJdbc.execute("ANALYZE ledger_entry")
        }
    }

    // ---- rendering -------------------------------------------------------------

    private fun renderMarkdown(results: BenchResults): String {
        val sb = StringBuilder()
        sb.appendLine("# TenantLedger benchmark results")
        sb.appendLine()
        sb.appendLine("Generated at `${results.generatedAt}` against tenant `${results.dataset.tenantSlug}`")
        sb.appendLine("(${results.dataset.tenantRows} rows for the tenant, ${results.dataset.totalRows} rows total).")
        sb.appendLine()
        sb.appendLine("${results.runs} timed runs per query plus ${results.warmupsPerQuery} discarded warmups.")
        sb.appendLine()
        sb.appendLine(
            "| Query | Workload | Baseline p50 / p95 (ms) | Indexed p50 / p95 (ms) | Pruned p50 / p95 (ms) | Speedup (p95 base/indexed) | Partitions scanned (C) |",
        )
        sb.appendLine("| --- | --- | --- | --- | --- | --- | --- |")
        results.queries.forEach { q ->
            sb.appendLine(
                "| ${q.id} | ${q.description} | %.2f / %.2f | %.2f / %.2f | %.2f / %.2f | %.2fx | %d / %d |".format(
                    q.baseline.p50Ms,
                    q.baseline.p95Ms,
                    q.indexed.p50Ms,
                    q.indexed.p95Ms,
                    q.partitionPruned.p50Ms,
                    q.partitionPruned.p95Ms,
                    q.speedupP95,
                    q.partitionsScanned,
                    results.totalPartitions,
                ),
            )
        }
        sb.appendLine()
        sb.appendLine("## Partition pruning (config C)")
        sb.appendLine()
        sb.appendLine(
            "`ledger_entry` has ${results.totalPartitions} partitions (12 monthly + DEFAULT). " +
                "Config C runs the same queries as config B but with values inlined so the planner prunes at plan time; " +
                "the number of partitions actually scanned is shown above and in the EXPLAIN plans.",
        )
        sb.appendLine()
        sb.appendLine("EXPLAIN plans saved to:")
        sb.appendLine()
        results.planFiles.forEach { sb.appendLine("- `$it`") }
        sb.appendLine()
        return sb.toString()
    }

    // ---- types -----------------------------------------------------------------

    private data class Target(
        val tenantId: UUID,
        val slug: String,
        val accountId: UUID,
        val externalRef: String,
        val fullFrom: Instant,
        val fullTo: Instant,
        val pageFrom: Instant,
        val pageTo: Instant,
    )

    private data class QuerySpec(
        val id: String,
        val description: String,
        val sql: String,
        val args: Array<Any?>,
    )

    private data class Latency(
        val p50Ms: Double,
        val p95Ms: Double,
    )

    private data class QueryResult(
        val id: String,
        val description: String,
        val baseline: Latency,
        val indexed: Latency,
        val partitionPruned: Latency,
        val speedupP95: Double,
        val partitionsScanned: Int,
        val partitionsPruned: Int,
    )

    private data class DatasetInfo(
        val tenantSlug: String,
        val tenantRows: Long,
        val totalRows: Long,
        val accountId: String,
        val rangeFrom: String,
        val rangeTo: String,
    )

    private data class BenchResults(
        val generatedAt: String,
        val runs: Int,
        val warmupsPerQuery: Int,
        val dataset: DatasetInfo,
        val queries: List<QueryResult>,
        val totalPartitions: Int,
        val planFiles: List<String>,
    )

    companion object {
        private const val WARMUPS = 2
        private val PARTITION_REGEX = Regex("on (?:public\\.)?(ledger_entry_\\d{4}_\\d{2}|ledger_entry_default)(?=\\s|$)")
        private const val DROP_ACCOUNT_INDEX = "DROP INDEX IF EXISTS idx_ledger_entry_tenant_account_occurred"
        private const val DROP_REF_INDEX = "DROP INDEX IF EXISTS idx_ledger_entry_tenant_external_ref"
        private const val CREATE_ACCOUNT_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_ledger_entry_tenant_account_occurred " +
                "ON ledger_entry (tenant_id, account_id, occurred_at DESC)"
        private const val CREATE_REF_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_ledger_entry_tenant_external_ref " +
                "ON ledger_entry (tenant_id, external_ref)"
    }
}
