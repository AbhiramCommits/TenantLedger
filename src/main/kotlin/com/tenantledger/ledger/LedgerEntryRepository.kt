package com.tenantledger.ledger

import org.springframework.jdbc.core.BatchPreparedStatementSetter
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.PreparedStatement
import java.sql.Timestamp
import java.util.UUID

@Repository
class LedgerEntryRepository(
    private val jdbc: JdbcTemplate,
) {
    private val entryMapper =
        RowMapper { rs, _ ->
            LedgerEntry(
                id = rs.getObject("id", UUID::class.java),
                tenantId = rs.getObject("tenant_id", UUID::class.java),
                accountId = rs.getObject("account_id", UUID::class.java),
                occurredAt = rs.getTimestamp("occurred_at").toInstant(),
                amountMinor = rs.getLong("amount_minor"),
                direction = rs.getString("direction"),
                externalRef = rs.getString("external_ref"),
                version = rs.getLong("version"),
                createdAt = rs.getTimestamp("created_at").toInstant(),
            )
        }

    fun insert(entry: LedgerEntry) {
        jdbc.update(
            """
            INSERT INTO ledger_entry
                (id, tenant_id, account_id, occurred_at, amount_minor, direction, external_ref, version, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            entry.id,
            entry.tenantId,
            entry.accountId,
            Timestamp.from(entry.occurredAt),
            entry.amountMinor,
            entry.direction,
            entry.externalRef,
            entry.version,
            Timestamp.from(entry.createdAt),
        )
    }

    fun batchInsert(entries: List<LedgerEntry>) {
        if (entries.isEmpty()) return
        jdbc.batchUpdate(
            """
            INSERT INTO ledger_entry
                (id, tenant_id, account_id, occurred_at, amount_minor, direction, external_ref, version, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            object : BatchPreparedStatementSetter {
                override fun setValues(
                    ps: PreparedStatement,
                    i: Int,
                ) {
                    val entry = entries[i]
                    ps.setObject(1, entry.id)
                    ps.setObject(2, entry.tenantId)
                    ps.setObject(3, entry.accountId)
                    ps.setTimestamp(4, Timestamp.from(entry.occurredAt))
                    ps.setLong(5, entry.amountMinor)
                    ps.setString(6, entry.direction)
                    ps.setString(7, entry.externalRef)
                    ps.setLong(8, entry.version)
                    ps.setTimestamp(9, Timestamp.from(entry.createdAt))
                }

                override fun getBatchSize(): Int = entries.size
            },
        )
    }

    /** Layer-1 predicate: tenant_id always comes from TenantContext. */
    fun findByIdAndTenant(
        tenantId: UUID,
        id: UUID,
    ): LedgerEntry? =
        jdbc
            .query(
                "SELECT * FROM ledger_entry WHERE tenant_id = ? AND id = ?",
                entryMapper,
                tenantId,
                id,
            ).firstOrNull()

    /**
     * Optimistic-locking update. Returns the number of rows affected; 0 means the
     * version changed underneath us (or the row does not belong to the tenant).
     */
    fun updateOptimistic(
        tenantId: UUID,
        id: UUID,
        expectedVersion: Long,
        amountMinor: Long,
        direction: String,
        externalRef: String?,
    ): Int =
        jdbc.update(
            """
            UPDATE ledger_entry
               SET amount_minor = ?, direction = ?, external_ref = ?, version = version + 1
             WHERE id = ? AND tenant_id = ? AND version = ?
            """.trimIndent(),
            amountMinor,
            direction,
            externalRef,
            id,
            tenantId,
            expectedVersion,
        )

    /**
     * Keyset page ordered by (occurred_at, id). The cursor tuple is exclusive.
     */
    fun page(
        tenantId: UUID,
        accountId: UUID,
        from: java.time.Instant,
        to: java.time.Instant,
        cursorOccurredAt: java.time.Instant?,
        cursorId: UUID?,
        limitPlusOne: Int,
    ): List<LedgerEntryRow> {
        val sql =
            StringBuilder(
                """
                SELECT e.*, a.code AS account_code
                  FROM ledger_entry e
                  JOIN ledger_account a ON a.id = e.account_id
                 WHERE e.tenant_id = ?
                   AND e.account_id = ?
                   AND e.occurred_at >= ?
                   AND e.occurred_at < ?
                """.trimIndent(),
            )
        val args = mutableListOf<Any?>(tenantId, accountId, Timestamp.from(from), Timestamp.from(to))
        if (cursorOccurredAt != null && cursorId != null) {
            sql.append(" AND (e.occurred_at, e.id) > (?, ?)")
            args.add(Timestamp.from(cursorOccurredAt))
            args.add(cursorId)
        }
        sql.append(" ORDER BY e.occurred_at, e.id LIMIT ?")
        args.add(limitPlusOne)

        return jdbc.query(sql.toString(), { rs, _ ->
            val entry = entryMapper.mapRow(rs, 0)!!
            LedgerEntryRow(entry, rs.getString("account_code"))
        }, *args.toTypedArray())
    }
}
