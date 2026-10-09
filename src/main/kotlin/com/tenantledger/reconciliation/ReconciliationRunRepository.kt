package com.tenantledger.reconciliation

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Repository
class ReconciliationRunRepository(
    private val jdbc: JdbcTemplate,
) {
    private val mapper =
        RowMapper { rs, _ ->
            ReconciliationRun(
                id = rs.getObject("id", UUID::class.java),
                tenantId = rs.getObject("tenant_id", UUID::class.java),
                status = rs.getString("status"),
                rangeFrom = rs.getTimestamp("range_from").toInstant(),
                rangeTo = rs.getTimestamp("range_to").toInstant(),
                rowsScanned = rs.getLong("rows_scanned"),
                chunksProcessed = rs.getInt("chunks_processed"),
                durationMs = rs.getLong("duration_ms"),
                dailyBalanceRows = rs.getLong("daily_balance_rows"),
                discrepancyCount = rs.getInt("discrepancy_count"),
                startedAt = rs.getTimestamp("started_at").toInstant(),
                finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
                error = rs.getString("error"),
            )
        }

    fun insertRunning(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): UUID =
        jdbc.queryForObject(
            """
            INSERT INTO reconciliation_run (tenant_id, status, range_from, range_to)
            VALUES (?, 'RUNNING', ?, ?)
            RETURNING id
            """.trimIndent(),
            UUID::class.java,
            tenantId,
            Timestamp.from(from),
            Timestamp.from(to),
        )

    fun markCompleted(
        id: UUID,
        stats: ReconcileStats,
    ) {
        jdbc.update(
            """
            UPDATE reconciliation_run
               SET status = 'COMPLETED',
                   rows_scanned = ?,
                   chunks_processed = ?,
                   duration_ms = ?,
                   daily_balance_rows = ?,
                   discrepancy_count = ?,
                   finished_at = now()
             WHERE id = ?
            """.trimIndent(),
            stats.rowsScanned,
            stats.chunksProcessed,
            stats.durationMs,
            stats.dailyBalanceRows,
            stats.discrepancies.size,
            id,
        )
    }

    fun markFailed(
        id: UUID,
        error: String,
    ) {
        jdbc.update(
            "UPDATE reconciliation_run SET status = 'FAILED', error = ?, finished_at = now() WHERE id = ?",
            error.take(2000),
            id,
        )
    }

    fun findById(
        tenantId: UUID,
        id: UUID,
    ): ReconciliationRun? =
        jdbc
            .query(
                "SELECT * FROM reconciliation_run WHERE tenant_id = ? AND id = ?",
                mapper,
                tenantId,
                id,
            ).firstOrNull()

    fun list(
        tenantId: UUID,
        limit: Int,
    ): List<ReconciliationRun> =
        jdbc.query(
            "SELECT * FROM reconciliation_run WHERE tenant_id = ? ORDER BY started_at DESC LIMIT ?",
            mapper,
            tenantId,
            limit,
        )
}
