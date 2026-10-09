package com.tenantledger.seed

import com.tenantledger.reconciliation.ReconciliationService
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.system.exitProcess

/**
 * Runs reconciliation synchronously for reporting/verification. Run with:
 *   ./gradlew reconcile --args="--tenant=seed-tenant-1"
 */
@Component
@Profile("reconcile")
class ReconcileCli(
    private val tenantRepository: TenantRepository,
    private val reconciliationService: ReconciliationService,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val months = args.getOptionValues("months")?.firstOrNull()?.toInt() ?: 12
        val defaultFrom =
            LocalDate
                .now(ZoneOffset.UTC)
                .withDayOfMonth(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
        val defaultTo = defaultFrom.atZone(ZoneOffset.UTC).plusMonths(months.toLong()).toInstant()
        val from = args.getOptionValues("from")?.firstOrNull()?.let(Instant::parse) ?: defaultFrom
        val to = args.getOptionValues("to")?.firstOrNull()?.let(Instant::parse) ?: defaultTo

        val slug = args.getOptionValues("tenant")?.firstOrNull()
        val tenants =
            if (slug != null) {
                listOfNotNull(tenantRepository.findBySlug(slug))
            } else {
                tenantRepository.findAll()
            }
        if (tenants.isEmpty()) {
            println("No tenants found to reconcile")
            return
        }

        var totalRows = 0L
        var totalDailyRows = 0L
        tenants.forEach { tenant ->
            TenantContext.set(tenant.id)
            try {
                val stats = reconciliationService.reconcile(tenant.id, from, to)
                totalRows += stats.rowsScanned
                totalDailyRows += stats.dailyBalanceRows
                println(
                    "tenant=${tenant.slug} rows_scanned=${stats.rowsScanned} chunks=${stats.chunksProcessed} " +
                        "daily_balance_rows=${stats.dailyBalanceRows} discrepancies=${stats.discrepancies.size} " +
                        "duration_ms=${stats.durationMs}",
                )
            } finally {
                TenantContext.clear()
            }
        }
        println(
            "reconciliation complete: tenants=${tenants.size} range=[$from, $to) " +
                "total_rows_scanned=$totalRows total_daily_balance_rows=$totalDailyRows",
        )
        System.out.flush()
        // @EnableScheduling keeps a non-daemon thread alive; exit explicitly for the CLI.
        exitProcess(0)
    }
}
