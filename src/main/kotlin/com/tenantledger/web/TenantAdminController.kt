package com.tenantledger.web

import com.tenantledger.tenant.Tenant
import com.tenantledger.tenant.TenantRepository
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class CreateTenantRequest(
    @field:NotBlank val slug: String,
    @field:NotBlank val name: String,
)

data class TenantResponse(
    val id: String,
    val slug: String,
    val name: String,
    val createdAt: String,
)

@RestController
@RequestMapping("/api/v1/tenants")
class TenantAdminController(
    private val tenantRepository: TenantRepository,
) {
    @PostMapping
    fun create(
        @Valid @RequestBody request: CreateTenantRequest,
    ): ResponseEntity<TenantResponse> {
        val tenant =
            try {
                tenantRepository.insert(request.slug, request.name)
            } catch (ex: DuplicateKeyException) {
                throw ConflictException("Tenant slug '${request.slug}' already exists")
            }
        return ResponseEntity.status(HttpStatus.CREATED).body(tenant.toResponse())
    }

    @GetMapping
    fun list(): List<TenantResponse> = tenantRepository.findAll().map { it.toResponse() }

    private fun Tenant.toResponse() = TenantResponse(id.toString(), slug, name, createdAt.toString())
}
