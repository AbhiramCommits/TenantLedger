package com.tenantledger.ledger

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.util.UUID

data class IdempotencyRecord(
    val requestHash: String,
    val responseBody: String,
)

@Repository
class IdempotencyRepository(
    private val jdbc: JdbcTemplate,
) {
    fun find(
        tenantId: UUID,
        key: String,
    ): IdempotencyRecord? =
        jdbc
            .query(
                "SELECT request_hash, response_body FROM idempotency_key WHERE tenant_id = ? AND key = ?",
                { rs, _ -> IdempotencyRecord(rs.getString("request_hash"), rs.getString("response_body")) },
                tenantId,
                key,
            ).firstOrNull()

    fun insert(
        tenantId: UUID,
        key: String,
        requestHash: String,
        responseBody: String,
    ): String =
        jdbc.queryForObject(
            """
            INSERT INTO idempotency_key (tenant_id, key, request_hash, response_body)
            VALUES (?, ?, ?, CAST(? AS jsonb))
            RETURNING response_body::text
            """.trimIndent(),
            String::class.java,
            tenantId,
            key,
            requestHash,
            responseBody,
        )
}
