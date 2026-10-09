package com.tenantledger.web

import com.tenantledger.account.LedgerAccount
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.tenant.TenantContext
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class CreateAccountRequest(
    @field:NotBlank val code: String,
    @field:NotBlank @field:Size(min = 3, max = 3) val currency: String,
)

data class AccountResponse(
    val id: String,
    val code: String,
    val currency: String,
    val createdAt: String,
)

@RestController
@RequestMapping("/api/v1/accounts")
class LedgerAccountController(
    private val accountRepository: LedgerAccountRepository,
) {
    @PostMapping
    fun create(
        @Valid @RequestBody request: CreateAccountRequest,
    ): ResponseEntity<AccountResponse> {
        val tenantId = TenantContext.require()
        val account =
            try {
                accountRepository.insert(tenantId, request.code, request.currency.uppercase())
            } catch (ex: DuplicateKeyException) {
                throw ConflictException("Account code '${request.code}' already exists for this tenant")
            }
        return ResponseEntity.status(HttpStatus.CREATED).body(account.toResponse())
    }

    @GetMapping
    fun list(): List<AccountResponse> = accountRepository.findAllByTenant(TenantContext.require()).map { it.toResponse() }

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: String,
    ): AccountResponse {
        val tenantId = TenantContext.require()
        val uuid =
            runCatching { java.util.UUID.fromString(id) }.getOrNull()
                ?: throw NotFoundException("Account $id not found")
        val account =
            accountRepository.findByIdAndTenant(tenantId, uuid)
                ?: throw NotFoundException("Account $id not found")
        return account.toResponse()
    }

    private fun LedgerAccount.toResponse() = AccountResponse(id.toString(), code, currency, createdAt.toString())
}
