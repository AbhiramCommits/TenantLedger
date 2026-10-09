package com.tenantledger.tenant

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class Tenant(
    val id: UUID,
    val slug: String,
    val name: String,
    val createdAt: Instant,
)

@Repository
class TenantRepository(
    private val jdbc: JdbcTemplate,
) {
    private val mapper =
        RowMapper { rs, _ ->
            Tenant(
                id = rs.getObject("id", UUID::class.java),
                slug = rs.getString("slug"),
                name = rs.getString("name"),
                createdAt = rs.getTimestamp("created_at").toInstant(),
            )
        }

    fun findIdBySlug(slug: String): UUID? =
        jdbc
            .query("SELECT id FROM tenant WHERE slug = ?", { rs, _ -> rs.getObject("id", UUID::class.java) }, slug)
            .firstOrNull()

    fun findBySlug(slug: String): Tenant? = jdbc.query("SELECT * FROM tenant WHERE slug = ?", mapper, slug).firstOrNull()

    fun findAll(): List<Tenant> = jdbc.query("SELECT * FROM tenant ORDER BY created_at", mapper)

    fun insert(
        slug: String,
        name: String,
    ): Tenant {
        val id = UUID.randomUUID()
        val createdAt = Instant.now()
        jdbc.update(
            "INSERT INTO tenant (id, slug, name, created_at) VALUES (?, ?, ?, ?)",
            id,
            slug,
            name,
            Timestamp.from(createdAt),
        )
        return Tenant(id, slug, name, createdAt)
    }
}
