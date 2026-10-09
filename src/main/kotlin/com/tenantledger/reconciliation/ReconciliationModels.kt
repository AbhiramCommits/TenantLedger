package com.tenantledger.reconciliation

import java.time.Instant
import java.util.UUID

data class DailyBalance(
    val tenantId: UUID,
    val accountId: UUID,
    val day: java.time.LocalDate,
    val debitTotalMinor: Long,
    val creditTotalMinor: Long,
    val netMinor: Long,
    val entryCount: Long,
)

data class Discrepancy(
    val accountId: UUID,
    val accountCode: String?,
    val rollupNetMinor: Long,
    val controlNetMinor: Long,
    val differenceMinor: Long,
)

data class ReconcileStats(
    val rowsScanned: Long,
    val chunksProcessed: Int,
    val dailyBalanceRows: Long,
    val discrepancies: List<Discrepancy>,
    val durationMs: Long,
)

data class ReconciliationRun(
    val id: UUID,
    val tenantId: UUID,
    val status: String,
    val rangeFrom: Instant,
    val rangeTo: Instant,
    val rowsScanned: Long,
    val chunksProcessed: Int,
    val durationMs: Long,
    val dailyBalanceRows: Long,
    val discrepancyCount: Int,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val error: String?,
)
