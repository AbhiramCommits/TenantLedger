package com.tenantledger.ledger

import com.tenantledger.PostgresIntegrationTest
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.tenant.ActorContext
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import com.tenantledger.web.ConflictException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OptimisticLockingTest : PostgresIntegrationTest() {
    @Autowired lateinit var tenantRepository: TenantRepository

    @Autowired lateinit var accountRepository: LedgerAccountRepository

    @Autowired lateinit var ledgerService: LedgerService

    @AfterEach
    fun cleanupContext() {
        TenantContext.clear()
        ActorContext.clear()
    }

    @Test
    fun `two concurrent updates from a fixed version - exactly one wins and one gets 409`() {
        val tenant = tenantRepository.insert("ol-${UUID.randomUUID()}", "Optimistic Tenant")
        TenantContext.set(tenant.id)
        accountRepository.insert(tenant.id, "CASH", "USD")
        val created =
            ledgerService.createSingle(
                "ol-create",
                CreateEntryRequest("CASH", Instant.parse("2026-06-01T00:00:00Z"), 1000, "DEBIT", "ol-ref"),
            )
        val entryId =
            UUID.fromString(
                com.fasterxml.jackson.databind
                    .ObjectMapper()
                    .readTree(created.body)["id"]
                    .asText(),
            )

        val startGate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val tasks =
                listOf(1111L, 2222L).map { newAmount ->
                    Callable {
                        TenantContext.set(tenant.id)
                        ActorContext.set("concurrent")
                        try {
                            startGate.await(5, TimeUnit.SECONDS)
                            ledgerService.update(
                                entryId,
                                UpdateEntryRequest(newAmount, "DEBIT", "ol-ref", version = 0),
                            )
                            "OK"
                        } catch (ex: ConflictException) {
                            "CONFLICT"
                        } finally {
                            TenantContext.clear()
                            ActorContext.clear()
                        }
                    }
                }
            val futures = tasks.map { executor.submit(it) }
            startGate.countDown()
            val outcomes = futures.map { it.get(30, TimeUnit.SECONDS) }

            assertEquals(1, outcomes.count { it == "OK" }, "expected exactly one successful update")
            assertEquals(1, outcomes.count { it == "CONFLICT" }, "expected exactly one 409")
        } finally {
            executor.shutdownNow()
        }

        TenantContext.set(tenant.id)
        val current = ledgerService.page("CASH", null, null, null, 10).items.single()
        assertEquals(1L, current.version)
        assertTrue(current.amountMinor == 1111L || current.amountMinor == 2222L)
    }
}
