package com.tenantledger.reconciliation

import com.tenantledger.tenant.TenantContext
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class StartRunRequest(
    val from: Instant? = null,
    val to: Instant? = null,
)

data class ReconciliationRunResponse(
    val id: String,
    val status: String,
    val rangeFrom: String,
    val rangeTo: String,
    val rowsScanned: Long,
    val chunksProcessed: Int,
    val durationMs: Long,
    val dailyBalanceRows: Long,
    val discrepancyCount: Int,
    val startedAt: String,
    val finishedAt: String?,
    val error: String?,
)

@RestController
@RequestMapping("/api/v1/reconciliation/runs")
class ReconciliationController(
    private val runService: ReconciliationRunService,
) {
    @PostMapping
    fun start(
        @RequestBody(required = false) request: StartRunRequest?,
    ): ResponseEntity<ReconciliationRunResponse> {
        val tenantId = TenantContext.require()
        val to = request?.to ?: Instant.now()
        val from = request?.from ?: to.minus(365, ChronoUnit.DAYS)
        val run = runService.start(tenantId, from, to)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(run.toResponse())
    }

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: String,
    ): ReconciliationRunResponse {
        val tenantId = TenantContext.require()
        val uuid =
            runCatching { UUID.fromString(id) }.getOrNull()
                ?: throw com.tenantledger.web.NotFoundException("Run $id not found")
        val run =
            runService.get(tenantId, uuid)
                ?: throw com.tenantledger.web.NotFoundException("Run $id not found")
        return run.toResponse()
    }

    @GetMapping
    fun list(
        @RequestParam(defaultValue = "50") limit: Int,
    ): List<ReconciliationRunResponse> {
        val tenantId = TenantContext.require()
        return runService.list(tenantId, limit).map { it.toResponse() }
    }

    private fun ReconciliationRun.toResponse() =
        ReconciliationRunResponse(
            id = id.toString(),
            status = status,
            rangeFrom = rangeFrom.toString(),
            rangeTo = rangeTo.toString(),
            rowsScanned = rowsScanned,
            chunksProcessed = chunksProcessed,
            durationMs = durationMs,
            dailyBalanceRows = dailyBalanceRows,
            discrepancyCount = discrepancyCount,
            startedAt = startedAt.toString(),
            finishedAt = finishedAt?.toString(),
            error = error,
        )
}
