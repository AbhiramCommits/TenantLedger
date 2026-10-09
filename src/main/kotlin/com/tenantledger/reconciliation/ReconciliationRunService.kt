package com.tenantledger.reconciliation

import com.tenantledger.tenant.ActorContext
import com.tenantledger.tenant.TenantContext
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor

@Service
class ReconciliationRunService(
    private val runRepository: ReconciliationRunRepository,
    private val reconciliationService: ReconciliationService,
    @Qualifier("reconciliationExecutor") private val executor: Executor,
) {
    /**
     * Persists a RUNNING run and kicks the heavy work onto the reconciliation
     * executor. The worker restores the tenant context because thread-locals do
     * not propagate across threads (and RLS needs app.tenant_id set).
     */
    fun start(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): ReconciliationRun {
        val runId = runRepository.insertRunning(tenantId, from, to)
        executor.execute {
            TenantContext.set(tenantId)
            try {
                val stats = reconciliationService.reconcile(tenantId, from, to)
                runRepository.markCompleted(runId, stats)
            } catch (ex: Exception) {
                runRepository.markFailed(runId, ex.message ?: ex.toString())
            } finally {
                TenantContext.clear()
                ActorContext.clear()
            }
        }
        return runRepository.findById(tenantId, runId)!!
    }

    fun get(
        tenantId: UUID,
        id: UUID,
    ): ReconciliationRun? = runRepository.findById(tenantId, id)

    fun list(
        tenantId: UUID,
        limit: Int,
    ): List<ReconciliationRun> = runRepository.list(tenantId, limit.coerceIn(1, 200))
}
