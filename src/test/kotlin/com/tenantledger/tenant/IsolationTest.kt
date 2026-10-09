package com.tenantledger.tenant

import com.tenantledger.PostgresIntegrationTest
import com.tenantledger.account.LedgerAccountRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@AutoConfigureMockMvc
class IsolationTest : PostgresIntegrationTest() {
    @Autowired
    lateinit var tenantRepository: TenantRepository

    @Autowired
    lateinit var accountRepository: LedgerAccountRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var mockMvc: MockMvc

    @AfterEach
    fun clearContext() {
        TenantContext.clear()
    }

    private fun uniqueSlug(prefix: String) = "$prefix-${UUID.randomUUID()}"

    @Test
    fun `tenant A cannot read or update tenant B accounts through the predicate layer`() {
        val tenantA = tenantRepository.insert(uniqueSlug("tenant-a"), "Tenant A")
        val tenantB = tenantRepository.insert(uniqueSlug("tenant-b"), "Tenant B")

        TenantContext.set(tenantA.id)
        val accountA = accountRepository.insert(tenantA.id, "CASH", "USD")

        TenantContext.set(tenantB.id)
        val accountB = accountRepository.insert(tenantB.id, "CASH", "USD")

        // A asks for B's account id explicitly -> predicate layer returns nothing.
        TenantContext.set(tenantA.id)
        assertNull(accountRepository.findByIdAndTenant(tenantA.id, accountB.id))
        assertEquals(accountA.id, accountRepository.findByIdAndTenant(tenantA.id, accountA.id)!!.id)

        // B is unaffected.
        TenantContext.set(tenantB.id)
        assertEquals("USD", accountRepository.findByIdAndTenant(tenantB.id, accountB.id)!!.currency)
    }

    @Test
    fun `RLS blocks a raw query when app tenant_id is set to the wrong tenant`() {
        val tenantA = tenantRepository.insert(uniqueSlug("rls-a"), "RLS A")
        val tenantB = tenantRepository.insert(uniqueSlug("rls-b"), "RLS B")

        TenantContext.set(tenantB.id)
        val accountB = accountRepository.insert(tenantB.id, "CASH", "USD")

        // Raw SQL with NO tenant predicate. RLS must still hide B's row from A.
        TenantContext.set(tenantA.id)
        val visibleRows = jdbc.queryForList("SELECT * FROM ledger_account WHERE id = ?", accountB.id)
        assertEquals(0, visibleRows.size)

        val updated = jdbc.update("UPDATE ledger_account SET currency = 'EUR' WHERE id = ?", accountB.id)
        assertEquals(0, updated)

        // Even a no-predicate aggregate over the whole table only sees A's tenant.
        val totalForA = jdbc.queryForObject("SELECT count(*) FROM ledger_account", Long::class.java) ?: -1L
        assertEquals(0L, totalForA)

        // B still sees and owns the row.
        TenantContext.set(tenantB.id)
        assertEquals("USD", accountRepository.findByIdAndTenant(tenantB.id, accountB.id)!!.currency)
    }

    @Test
    fun `missing tenant header is rejected with 400`() {
        mockMvc
            .perform(get("/api/v1/accounts"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.title").value("Missing tenant header"))
    }

    @Test
    fun `unknown tenant slug is rejected with 404`() {
        mockMvc
            .perform(get("/api/v1/accounts").header(TenantFilter.HEADER, "does-not-exist"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.title").value("Unknown tenant"))
    }

    @Test
    fun `valid tenant header scopes the account listing`() {
        val tenant = tenantRepository.insert(uniqueSlug("listing"), "Listing Tenant")
        TenantContext.set(tenant.id)
        accountRepository.insert(tenant.id, "REV", "USD")
        TenantContext.clear()

        mockMvc
            .perform(
                get("/api/v1/accounts")
                    .header(TenantFilter.HEADER, tenant.slug)
                    .contentType(MediaType.APPLICATION_JSON),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].code").value("REV"))
    }
}
