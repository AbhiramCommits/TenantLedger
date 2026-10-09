package com.tenantledger.ledger

import com.tenantledger.PostgresIntegrationTest
import com.tenantledger.account.LedgerAccount
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.tenant.ActorContext
import com.tenantledger.tenant.Tenant
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantFilter
import com.tenantledger.tenant.TenantRepository
import com.tenantledger.web.ConflictException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@AutoConfigureMockMvc
class IdempotencyTest : PostgresIntegrationTest() {
    @Autowired lateinit var tenantRepository: TenantRepository

    @Autowired lateinit var accountRepository: LedgerAccountRepository

    @Autowired lateinit var ledgerService: LedgerService

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var mockMvc: MockMvc

    @AfterEach
    fun cleanupContext() {
        TenantContext.clear()
        ActorContext.clear()
    }

    private fun fixture(): Pair<Tenant, LedgerAccount> {
        val tenant = tenantRepository.insert("idem-${UUID.randomUUID()}", "Idempotency Tenant")
        TenantContext.set(tenant.id)
        val account = accountRepository.insert(tenant.id, "CASH", "USD")
        return tenant to account
    }

    @Test
    fun `replay returns identical body and creates exactly one row`() {
        val (tenant, _) = fixture()
        val request = CreateEntryRequest("CASH", Instant.parse("2026-05-01T10:00:00Z"), 1500, "DEBIT", "ref-1")

        val first = ledgerService.createSingle("key-1", request)
        assertTrue(first.created)
        assertFalse(first.replayed)

        val second = ledgerService.createSingle("key-1", request)
        assertTrue(second.replayed)
        assertFalse(second.created)
        assertEquals(first.body, second.body)

        val entries =
            jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entry WHERE tenant_id = ? AND external_ref = 'ref-1'",
                Long::class.java,
                tenant.id,
            )
        assertEquals(1L, entries)

        val idempotencyRows =
            jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_key WHERE tenant_id = ? AND key = 'key-1'",
                Long::class.java,
                tenant.id,
            )
        assertEquals(1L, idempotencyRows)
    }

    @Test
    fun `same key with a different body returns 409`() {
        fixture()
        val original = CreateEntryRequest("CASH", Instant.parse("2026-05-01T10:00:00Z"), 1500, "DEBIT", "ref-2")
        ledgerService.createSingle("key-2", original)

        val different = CreateEntryRequest("CASH", Instant.parse("2026-05-01T10:00:00Z"), 9999, "DEBIT", "ref-2")
        val conflict =
            assertThrows(ConflictException::class.java) {
                ledgerService.createSingle("key-2", different)
            }
        assertTrue(conflict.message.contains("different request"))
    }

    @Test
    fun `replay over HTTP returns 200 with Idempotency-Replayed and does not duplicate`() {
        val (tenant, _) = fixture()
        TenantContext.clear()

        val payload =
            """
            {"accountCode":"CASH","occurredAt":"2026-05-02T00:00:00Z",
             "amountMinor":250,"direction":"CREDIT","externalRef":"http-1"}
            """.trimIndent()

        mockMvc
            .perform(
                post("/api/v1/ledger/entries")
                    .header(TenantFilter.HEADER, tenant.slug)
                    .header("Idempotency-Key", "http-key")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload),
            ).andExpect(status().isCreated)

        mockMvc
            .perform(
                post("/api/v1/ledger/entries")
                    .header(TenantFilter.HEADER, tenant.slug)
                    .header("Idempotency-Key", "http-key")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload),
            ).andExpect(status().isOk)
            .andExpect(header().string("Idempotency-Replayed", "true"))

        TenantContext.set(tenant.id)
        val rows =
            jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entry WHERE tenant_id = ? AND external_ref = 'http-1'",
                Long::class.java,
                tenant.id,
            )
        assertEquals(1L, rows)
    }
}
