package com.tenantledger.account

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

data class LedgerAccount(
    val id: UUID,
    val tenantId: UUID,
    val code: String,
    val currency: String,
    val createdAt: Instant,
)

@Repository
class LedgerAccountRepository(
    private val jdbc: JdbcTemplate,
) {
    private val mapper =
        RowMapper { rs, _ ->
            LedgerAccount(
                id = rs.getObject("id", UUID::class.java),
                tenantId = rs.getObject("tenant_id", UUID::class.java),
                code = rs.getString("code"),
                currency = rs.getString("currency"),
                createdAt = rs.getTimestamp("created_at").toInstant(),
            )
        }

    fun insert(
        tenantId: UUID,
        code: String,
        currency: String,
    ): LedgerAccount {
        val id = UUID.randomUUID()
        val createdAt = Instant.now()
        jdbc.update(
            "INSERT INTO ledger_account (id, tenant_id, code, currency, created_at) VALUES (?, ?, ?, ?, ?)",
            id,
            tenantId,
            code,
            currency,
            java.sql.Timestamp.from(createdAt),
        )
        return LedgerAccount(id, tenantId, code, currency, createdAt)
    }

    /** Layer-1 predicate: tenant id is always taken from TenantContext, never the caller. */
    fun findByIdAndTenant(
        tenantId: UUID,
        id: UUID,
    ): LedgerAccount? =
        jdbc
            .query(
                "SELECT * FROM ledger_account WHERE tenant_id = ? AND id = ?",
                mapper,
                tenantId,
                id,
            ).firstOrNull()

    fun findAllByTenant(tenantId: UUID): List<LedgerAccount> =
        jdbc.query(
            "SELECT * FROM ledger_account WHERE tenant_id = ? ORDER BY code",
            mapper,
            tenantId,
        )

    fun findByTenantAndCode(
        tenantId: UUID,
        code: String,
    ): LedgerAccount? =
        jdbc
            .query(
                "SELECT * FROM ledger_account WHERE tenant_id = ? AND code = ?",
                mapper,
                tenantId,
                code,
            ).firstOrNull()
}
