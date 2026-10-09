package com.tenantledger.ledger

import com.fasterxml.jackson.databind.ObjectMapper
import com.tenantledger.PostgresIntegrationTest
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.audit.AuditRepository
import com.tenantledger.tenant.ActorContext
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

class AuditTrailTest : PostgresIntegrationTest() {
    @Autowired lateinit var tenantRepository: TenantRepository

    @Autowired lateinit var accountRepository: LedgerAccountRepository

    @Autowired lateinit var ledgerService: LedgerService

    @Autowired lateinit var auditRepository: AuditRepository

    @Autowired lateinit var objectMapper: ObjectMapper

    @AfterEach
    fun cleanupContext() {
        TenantContext.clear()
        ActorContext.clear()
    }

    @Test
    fun `insert plus update produce exactly two audit rows with correct before and after deltas`() {
        val tenant = tenantRepository.insert("audit-${UUID.randomUUID()}", "Audit Tenant")
        TenantContext.set(tenant.id)
        ActorContext.set("tester")
        accountRepository.insert(tenant.id, "CASH", "USD")

        val created =
            ledgerService.createSingle(
                "audit-create",
                CreateEntryRequest("CASH", Instant.parse("2026-07-01T00:00:00Z"), 5000, "DEBIT", "audit-ref"),
            )
        val entryId = UUID.fromString(objectMapper.readTree(created.body)["id"].asText())

        ledgerService.update(
            entryId,
            UpdateEntryRequest(7500, "DEBIT", "audit-ref", version = 0),
        )

        assertEquals(2L, auditRepository.countForEntity(tenant.id, entryId.toString()))

        val events = auditRepository.findByEntity(tenant.id, entryId.toString(), 10)
        val updated = events.first { it.action == "LEDGER_ENTRY_UPDATED" }
        val inserted = events.first { it.action == "LEDGER_ENTRY_CREATED" }

        assertEquals("tester", updated.actor)
        assertEquals("tester", inserted.actor)

        val before = objectMapper.readTree(updated.beforeJson)
        val after = objectMapper.readTree(updated.afterJson)
        assertEquals(5000L, before["amountMinor"].asLong())
        assertEquals(0L, before["version"].asLong())
        assertEquals(7500L, after["amountMinor"].asLong())
        assertEquals(1L, after["version"].asLong())

        // Create event has no before image.
        assertEquals(null, inserted.beforeJson)
    }
}
