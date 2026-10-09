package com.tenantledger.reconciliation

import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Service
class ReconciliationService(
    private val repository: ReconciliationRepository,
) {
    /**
     * Rolls ledger_entry up into daily_balance for [from, to), chunked by
     * calendar month (chunks align with partition boundaries so each chunk reads
     * a single partition). Re-runs upsert, so the job is restartable.
     */
    fun reconcile(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): ReconcileStats {
        require(from < to) { "range_from must be before range_to" }
        val started = System.nanoTime()

        val rowsScanned = repository.countEntries(tenantId, from, to)

        val fromMonth = LocalDate.ofInstant(from, ZoneOffset.UTC).withDayOfMonth(1)
        val toMonth = LocalDate.ofInstant(to.minusNanos(1), ZoneOffset.UTC).withDayOfMonth(1)

        var chunks = 0
        var month = fromMonth
        while (!month.isAfter(toMonth)) {
            val chunkStart = maxOf(from, month.atStartOfDay(ZoneOffset.UTC).toInstant())
            val nextMonth = month.plusMonths(1)
            val chunkEnd = minOf(to, nextMonth.atStartOfDay(ZoneOffset.UTC).toInstant())
            if (chunkStart < chunkEnd) {
                repository.upsertRange(tenantId, chunkStart, chunkEnd)
                chunks++
            }
            month = nextMonth
        }

        val dailyRows = repository.countDailyBalance(tenantId, from, to)
        val discrepancies = repository.findDiscrepancies(tenantId, from, to)
        val durationMs = (System.nanoTime() - started) / 1_000_000
        return ReconcileStats(rowsScanned, chunks, dailyRows, discrepancies, durationMs)
    }
}
