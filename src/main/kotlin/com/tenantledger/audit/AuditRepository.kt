package com.tenantledger.audit

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

data class AuditEvent(
    val id: Long,
    val tenantId: UUID?,
    val actor: String?,
    val action: String,
    val entityType: String,
    val entityId: String?,
    val beforeJson: String?,
    val afterJson: String?,
    val at: Instant,
)

@Repository
class AuditRepository(
    private val jdbc: JdbcTemplate,
) {
    private val mapper =
        RowMapper { rs, _ ->
            AuditEvent(
                id = rs.getLong("id"),
                tenantId = rs.getObject("tenant_id", UUID::class.java),
                actor = rs.getString("actor"),
                action = rs.getString("action"),
                entityType = rs.getString("entity_type"),
                entityId = rs.getString("entity_id"),
                beforeJson = rs.getString("before_json"),
                afterJson = rs.getString("after_json"),
                at = rs.getTimestamp("at").toInstant(),
            )
        }

    fun insert(
        tenantId: UUID,
        actor: String,
        action: String,
        entityType: String,
        entityId: String?,
        beforeJson: String?,
        afterJson: String?,
    ) {
        jdbc.update(
            """
            INSERT INTO audit_event
                (tenant_id, actor, action, entity_type, entity_id, before_json, after_json)
            VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))
            """.trimIndent(),
            tenantId,
            actor,
            action,
            entityType,
            entityId,
            beforeJson,
            afterJson,
        )
    }

    fun findByEntity(
        tenantId: UUID,
        entityId: String,
        limit: Int,
    ): List<AuditEvent> =
        jdbc.query(
            """
            SELECT * FROM audit_event
             WHERE tenant_id = ? AND entity_id = ?
             ORDER BY id DESC
             LIMIT ?
            """.trimIndent(),
            mapper,
            tenantId,
            entityId,
            limit,
        )

    fun findAll(
        tenantId: UUID,
        limit: Int,
    ): List<AuditEvent> =
        jdbc.query(
            "SELECT * FROM audit_event WHERE tenant_id = ? ORDER BY id DESC LIMIT ?",
            mapper,
            tenantId,
            limit,
        )

    fun countForEntity(
        tenantId: UUID,
        entityId: String,
    ): Long =
        jdbc.queryForObject(
            "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND entity_id = ?",
            Long::class.java,
            tenantId,
            entityId,
        ) ?: 0L
}
