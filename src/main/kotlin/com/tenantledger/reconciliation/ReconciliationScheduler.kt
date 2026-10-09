package com.tenantledger.reconciliation

import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Nightly entry point. Disabled by default; set
 * tenantledger.reconciliation.scheduled-enabled=true (env
 * RECONCILE_SCHEDULED_ENABLED) to turn it on.
 */
@Component
class ReconciliationScheduler(
    private val tenantRepository: TenantRepository,
    private val runService: ReconciliationRunService,
    @Value("\${tenantledger.reconciliation.scheduled-enabled:false}") private val enabled: Boolean,
) {

    @Scheduled(cron = "\${tenantledger.reconciliation.cron:0 0 2 * * *}")
    fun nightly() {
        if (!enabled) return
        val to = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant()
        val from = to.minus(1, ChronoUnit.DAYS)
        tenantRepository.findAll().forEach { tenant ->
            TenantContext.set(tenant.id)
            try {
                runService.start(tenant.id, from, to)
            } finally {
                TenantContext.clear()
            }
        }
    }

    fun reconcileWindow(to: Instant): Pair<Instant, Instant> =
        to.minus(1, ChronoUnit.DAYS) to to
}
