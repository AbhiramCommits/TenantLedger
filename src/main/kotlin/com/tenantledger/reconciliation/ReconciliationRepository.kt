package com.tenantledger.reconciliation

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Repository
class ReconciliationRepository(
    private val jdbc: JdbcTemplate,
) {
    fun countEntries(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): Long =
        jdbc.queryForObject(
            "SELECT count(*) FROM ledger_entry WHERE tenant_id = ? AND occurred_at >= ? AND occurred_at < ?",
            Long::class.java,
            tenantId,
            Timestamp.from(from),
            Timestamp.from(to),
        ) ?: 0L

    /**
     * One aggregation statement for one chunk. Groups by (tenant, account, UTC day)
     * and upserts into daily_balance so re-runs are idempotent. Bounded result set
     * per chunk keeps memory flat.
     */
    fun upsertRange(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): Int =
        jdbc.update(
            """
            INSERT INTO daily_balance
                (tenant_id, account_id, day, debit_total_minor, credit_total_minor, net_minor, entry_count, updated_at)
            SELECT
                tenant_id,
                account_id,
                (occurred_at AT TIME ZONE 'UTC')::date AS day,
                COALESCE(SUM(amount_minor) FILTER (WHERE direction = 'DEBIT'), 0),
                COALESCE(SUM(amount_minor) FILTER (WHERE direction = 'CREDIT'), 0),
                COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END), 0),
                COUNT(*),
                now()
              FROM ledger_entry
             WHERE tenant_id = ?
               AND occurred_at >= ?
               AND occurred_at < ?
             GROUP BY tenant_id, account_id, (occurred_at AT TIME ZONE 'UTC')::date
            ON CONFLICT (tenant_id, account_id, day) DO UPDATE SET
                debit_total_minor = EXCLUDED.debit_total_minor,
                credit_total_minor = EXCLUDED.credit_total_minor,
                net_minor = EXCLUDED.net_minor,
                entry_count = EXCLUDED.entry_count,
                updated_at = now()
            """.trimIndent(),
            tenantId,
            Timestamp.from(from),
            Timestamp.from(to),
        )

    fun countDailyBalance(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): Long =
        jdbc.queryForObject(
            "SELECT count(*) FROM daily_balance WHERE tenant_id = ? AND day >= ? AND day < ?",
            Long::class.java,
            tenantId,
            Date.valueOf(LocalDate.ofInstant(from, java.time.ZoneOffset.UTC)),
            Date.valueOf(LocalDate.ofInstant(to, java.time.ZoneOffset.UTC)),
        ) ?: 0L

    /**
     * Control-total discrepancy report: compares the daily_balance rollup against
     * a control total recomputed directly from ledger_entry. A FULL OUTER JOIN
     * catches accounts present on only one side.
     */
    fun findDiscrepancies(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): List<Discrepancy> {
        val fromDate = Date.valueOf(LocalDate.ofInstant(from, java.time.ZoneOffset.UTC))
        val toDate = Date.valueOf(LocalDate.ofInstant(to, java.time.ZoneOffset.UTC))
        val mapper =
            RowMapper { rs, _ ->
                val rollup = rs.getLong("rollup_net")
                val control = rs.getLong("control_net")
                Discrepancy(
                    accountId = rs.getObject("account_id", UUID::class.java),
                    accountCode = rs.getString("account_code"),
                    rollupNetMinor = rollup,
                    controlNetMinor = control,
                    differenceMinor = rollup - control,
                )
            }
        return jdbc.query(
            """
            WITH rollup AS (
                SELECT account_id, SUM(net_minor) AS net
                  FROM daily_balance
                 WHERE tenant_id = ? AND day >= ? AND day < ?
                 GROUP BY account_id
            ), control AS (
                SELECT account_id,
                       SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END) AS net
                  FROM ledger_entry
                 WHERE tenant_id = ? AND occurred_at >= ? AND occurred_at < ?
                 GROUP BY account_id
            )
            SELECT COALESCE(r.account_id, c.account_id) AS account_id,
                   a.code AS account_code,
                   COALESCE(r.net, 0) AS rollup_net,
                   COALESCE(c.net, 0) AS control_net
              FROM rollup r
              FULL OUTER JOIN control c ON r.account_id = c.account_id
              LEFT JOIN ledger_account a ON a.id = COALESCE(r.account_id, c.account_id)
             WHERE COALESCE(r.net, 0) <> COALESCE(c.net, 0)
             ORDER BY account_id
            """.trimIndent(),
            mapper,
            tenantId,
            fromDate,
            toDate,
            tenantId,
            Timestamp.from(from),
            Timestamp.from(to),
        )
    }
}
