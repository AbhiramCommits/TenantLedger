package com.tenantledger.web

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.tenantledger.audit.AuditEvent
import com.tenantledger.audit.AuditRepository
import com.tenantledger.tenant.TenantContext
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class AuditEventResponse(
    val id: Long,
    val actor: String?,
    val action: String,
    val entityType: String,
    val entityId: String?,
    val before: JsonNode?,
    val after: JsonNode?,
    val at: String,
)

@RestController
@RequestMapping("/api/v1/audit")
class AuditController(
    private val auditRepository: AuditRepository,
    private val objectMapper: ObjectMapper,
) {
    @GetMapping
    fun list(
        @RequestParam(required = false) entityId: String?,
        @RequestParam(defaultValue = "50") limit: Int,
    ): List<AuditEventResponse> {
        val tenantId = TenantContext.require()
        val safeLimit = limit.coerceIn(1, 500)
        val events =
            if (entityId != null) {
                auditRepository.findByEntity(tenantId, entityId, safeLimit)
            } else {
                auditRepository.findAll(tenantId, safeLimit)
            }
        return events.map { it.toResponse() }
    }

    private fun AuditEvent.toResponse() =
        AuditEventResponse(
            id = id,
            actor = actor,
            action = action,
            entityType = entityType,
            entityId = entityId,
            before = beforeJson?.let { objectMapper.readTree(it) },
            after = afterJson?.let { objectMapper.readTree(it) },
            at = at.toString(),
        )
}
