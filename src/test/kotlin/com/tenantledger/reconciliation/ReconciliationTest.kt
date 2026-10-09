package com.tenantledger.reconciliation

import com.tenantledger.PostgresIntegrationTest
import com.tenantledger.account.LedgerAccount
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.ledger.LedgerEntry
import com.tenantledger.ledger.LedgerEntryRepository
import com.tenantledger.tenant.TenantContext
import com.tenantledger.tenant.TenantRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID

class ReconciliationTest : PostgresIntegrationTest() {
    @Autowired lateinit var tenantRepository: TenantRepository

    @Autowired lateinit var accountRepository: LedgerAccountRepository

    @Autowired lateinit var entryRepository: LedgerEntryRepository

    @Autowired lateinit var reconciliationService: ReconciliationService

    @Autowired lateinit var jdbc: JdbcTemplate

    private val from: Instant = Instant.parse("2027-01-01T00:00:00Z")
    private val to: Instant = Instant.parse("2027-02-01T00:00:00Z")

    @AfterEach
    fun cleanupContext() = TenantContext.clear()

    private fun insertEntry(
        tenantId: UUID,
        account: LedgerAccount,
        occurredAt: Instant,
        amount: Long,
        direction: String,
    ) {
        entryRepository.insert(
            LedgerEntry(
                id = UUID.randomUUID(),
                tenantId = tenantId,
                accountId = account.id,
                occurredAt = occurredAt,
                amountMinor = amount,
                direction = direction,
                externalRef = null,
                version = 0,
                createdAt = Instant.now(),
            ),
        )
    }

    @Test
    fun `reconciliation produces exact per day balances`() {
        val tenant = tenantRepository.insert("recon-${UUID.randomUUID()}", "Recon")
        TenantContext.set(tenant.id)
        val cash = accountRepository.insert(tenant.id, "CASH", "USD")

        insertEntry(tenant.id, cash, Instant.parse("2027-01-01T10:00:00Z"), 1000, "DEBIT")
        insertEntry(tenant.id, cash, Instant.parse("2027-01-01T12:00:00Z"), 300, "CREDIT")
        insertEntry(tenant.id, cash, Instant.parse("2027-01-02T09:00:00Z"), 500, "DEBIT")

        val stats = reconciliationService.reconcile(tenant.id, from, to)

        assertEquals(3L, stats.rowsScanned)
        assertEquals(2L, stats.dailyBalanceRows)
        assertEquals(1, stats.chunksProcessed)
        assertTrue(stats.discrepancies.isEmpty())

        val day1 =
            jdbc.queryForMap(
                "SELECT * FROM daily_balance WHERE tenant_id = ? AND account_id = ? AND day = DATE '2027-01-01'",
                tenant.id,
                cash.id,
            )
        assertEquals(1000L, (day1["debit_total_minor"] as Number).toLong())
        assertEquals(300L, (day1["credit_total_minor"] as Number).toLong())
        assertEquals(700L, (day1["net_minor"] as Number).toLong())
        assertEquals(2L, (day1["entry_count"] as Number).toLong())

        val day2 =
            jdbc.queryForMap(
                "SELECT * FROM daily_balance WHERE tenant_id = ? AND account_id = ? AND day = DATE '2027-01-02'",
                tenant.id,
                cash.id,
            )
        assertEquals(500L, (day2["net_minor"] as Number).toLong())
        assertEquals(1L, (day2["entry_count"] as Number).toLong())
    }

    @Test
    fun `idempotent re-run produces identical daily_balance rows`() {
        val tenant = tenantRepository.insert("recon-idem-${UUID.randomUUID()}", "Recon Idem")
        TenantContext.set(tenant.id)
        val cash = accountRepository.insert(tenant.id, "CASH", "USD")
        insertEntry(tenant.id, cash, Instant.parse("2027-01-05T10:00:00Z"), 4000, "DEBIT")
        insertEntry(tenant.id, cash, Instant.parse("2027-01-05T11:00:00Z"), 2500, "CREDIT")

        reconciliationService.reconcile(tenant.id, from, to)
        val first = dailyBalanceRows(tenant.id)
        reconciliationService.reconcile(tenant.id, from, to)
        val second = dailyBalanceRows(tenant.id)

        assertEquals(first, second)
        assertEquals(1, second.size)
        assertEquals(
            1,
            jdbc.queryForObject(
                "SELECT count(*) FROM daily_balance WHERE tenant_id = ?",
                Int::class.java,
                tenant.id,
            ),
        )
    }

    private fun dailyBalanceRows(tenantId: UUID): List<Map<String, Any>> =
        jdbc.queryForList(
            """
            SELECT tenant_id, account_id, day, debit_total_minor, credit_total_minor, net_minor, entry_count
              FROM daily_balance
             WHERE tenant_id = ?
             ORDER BY account_id, day
            """.trimIndent(),
            tenantId,
        )

    @Test
    fun `injected imbalance is reported as a discrepancy`() {
        val tenant = tenantRepository.insert("recon-bad-${UUID.randomUUID()}", "Recon Bad")
        TenantContext.set(tenant.id)
        val cash = accountRepository.insert(tenant.id, "CASH", "USD")
        val emptyAccount = accountRepository.insert(tenant.id, "EMPTY", "USD")
        insertEntry(tenant.id, cash, Instant.parse("2027-01-03T10:00:00Z"), 1000, "DEBIT")

        // Inject an imbalance that the upsert will not overwrite: a rollup row for an
        // account that has no ledger entries in the range.
        jdbc.update(
            """
            INSERT INTO daily_balance (tenant_id, account_id, day, debit_total_minor, credit_total_minor, net_minor, entry_count)
            VALUES (?, ?, DATE '2027-01-03', 777, 0, 777, 0)
            """.trimIndent(),
            tenant.id,
            emptyAccount.id,
        )

        val stats = reconciliationService.reconcile(tenant.id, from, to)

        assertEquals(1, stats.discrepancies.size)
        val discrepancy = stats.discrepancies.single()
        assertEquals(emptyAccount.id, discrepancy.accountId)
        assertEquals(777L, discrepancy.rollupNetMinor)
        assertEquals(0L, discrepancy.controlNetMinor)
        assertEquals(777L, discrepancy.differenceMinor)
    }
}
