package com.tenantledger.seed

import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.SplittableRandom
import java.util.UUID
import javax.sql.DataSource
import kotlin.system.exitProcess

/**
 * Bulk data generator. Run with:
 *   ./gradlew seed --args="--tenants=5 --entries=2000000"
 *
 * Loads through large JDBC batches (rows are streamed one batch at a time, so
 * memory is flat). COPY FROM is not usable here because it is incompatible with
 * row-level security on ledger_entry.
 */
@Component
@Profile("seed")
class SeedRunner(
    private val dataSource: DataSource,
    private val jdbc: JdbcTemplate,
    private val tenantRepository: TenantRepository,
    private val accountRepository: LedgerAccountRepository,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val tenants = args.getOptionValues("tenants")?.firstOrNull()?.toInt() ?: 5
        val entries = args.getOptionValues("entries")?.firstOrNull()?.toLong() ?: 2_000_000L
        val months = args.getOptionValues("months")?.firstOrNull()?.toInt() ?: 12
        val accountsPerTenant = args.getOptionValues("accounts")?.firstOrNull()?.toInt() ?: 5
        val fresh = args.containsOption("fresh")

        val start =
            LocalDate
                .now(ZoneOffset.UTC)
                .withDayOfMonth(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
        val end = start.atZone(ZoneOffset.UTC).plusMonths(months.toLong()).toInstant()

        println("Seeding $entries entries across $tenants tenants over [$start, $end), fresh=$fresh")

        val fixtures =
            (1..tenants).map { index ->
                val slug = "seed-tenant-$index"
                val tenant = tenantRepository.findBySlug(slug) ?: tenantRepository.insert(slug, "Seed Tenant $index")
                TenantContext.set(tenant.id)
                if (fresh) {
                    clearTenant(tenant.id)
                }
                val accounts =
                    (1..accountsPerTenant).map { a ->
                        accountRepository.findByTenantAndCode(tenant.id, "ACC-$a")
                            ?: accountRepository.insert(tenant.id, "ACC-$a", "USD")
                    }
                TenantContext.clear()
                SeedTenant(tenant.id, slug, accounts.map { it.id })
            }

        val startNanos = System.nanoTime()
        var written = 0L
        fixtures.forEachIndexed { index, fixture ->
            val share = entries / tenants + if (index < (entries % tenants).toInt()) 1 else 0
            if (share > 0) {
                loadTenant(fixture, share, start, end)
                written += share
            }
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
        val rowsPerSec = if (elapsedMs == 0L) written else written * 1000 / elapsedMs
        println("Seeded $written rows in ${elapsedMs}ms ($rowsPerSec rows/sec)")
        System.out.flush()
        // @EnableScheduling keeps a non-daemon thread alive; exit explicitly for the CLI.
        exitProcess(0)
    }

    private fun clearTenant(tenantId: UUID) {
        TenantContext.set(tenantId)
        jdbc.update("DELETE FROM ledger_entry WHERE tenant_id = ?", tenantId)
        jdbc.update("DELETE FROM daily_balance WHERE tenant_id = ?", tenantId)
        jdbc.update("DELETE FROM audit_event WHERE tenant_id = ?", tenantId)
    }

    private fun loadTenant(
        fixture: SeedTenant,
        count: Long,
        start: Instant,
        end: Instant,
    ) {
        TenantContext.set(fixture.tenantId)
        val startEpoch = start.epochSecond
        val rangeSeconds = (end.epochSecond - startEpoch).coerceAtLeast(1)
        val random = SplittableRandom(fixture.tenantId.mostSignificantBits)
        val accountCount = fixture.accountIds.size

        val connection = dataSource.connection
        try {
            connection.autoCommit = false
            connection.prepareStatement(INSERT_SQL).use { statement ->
                var inBatch = 0
                for (i in 0 until count) {
                    statement.setObject(1, UUID.randomUUID())
                    statement.setObject(2, fixture.tenantId)
                    statement.setObject(3, fixture.accountIds[random.nextInt(accountCount)])
                    statement.setTimestamp(4, Timestamp.from(Instant.ofEpochSecond(startEpoch + random.nextLong(rangeSeconds))))
                    statement.setLong(5, 1 + random.nextLong(1_000_000))
                    statement.setString(6, if (random.nextBoolean()) "DEBIT" else "CREDIT")
                    statement.setString(7, "seed-${fixture.slug}-$i")
                    statement.addBatch()
                    inBatch++
                    if (inBatch == BATCH_SIZE) {
                        statement.executeBatch()
                        inBatch = 0
                    }
                }
                if (inBatch > 0) {
                    statement.executeBatch()
                }
            }
            connection.commit()
        } finally {
            connection.close()
            TenantContext.clear()
        }
    }

    private data class SeedTenant(
        val tenantId: UUID,
        val slug: String,
        val accountIds: List<UUID>,
    )

    companion object {
        private const val BATCH_SIZE = 2000
        private const val INSERT_SQL =
            "INSERT INTO ledger_entry (id, tenant_id, account_id, occurred_at, amount_minor, direction, external_ref) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)"
    }
}
