package com.tenantledger.tenant

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Resolves the `X-Tenant-Slug` header to a tenant id and installs it into
 * [TenantContext] for the duration of the request.
 *
 * - missing header  -> 400
 * - unknown slug    -> 404
 *
 * Tenant-admin and actuator endpoints are exempt because they are not
 * tenant-scoped.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class TenantFilter(
    private val tenantRepository: TenantRepository,
    private val objectMapper: ObjectMapper,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val path = request.requestURI
        return path.startsWith("/actuator") ||
            path == "/api/v1/tenants" ||
            path.startsWith("/api/v1/tenants/")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val slug = request.getHeader(HEADER)
        if (slug.isNullOrBlank()) {
            writeProblem(response, 400, "Missing tenant header", "The '$HEADER' header is required")
            return
        }
        val tenantId = tenantRepository.findIdBySlug(slug)
        if (tenantId == null) {
            writeProblem(response, 404, "Unknown tenant", "No tenant with slug '$slug'")
            return
        }
        TenantContext.set(tenantId)
        ActorContext.set(request.getHeader(ACTOR_HEADER))
        try {
            filterChain.doFilter(request, response)
        } finally {
            TenantContext.clear()
            ActorContext.clear()
        }
    }

    private fun writeProblem(
        response: HttpServletResponse,
        status: Int,
        title: String,
        detail: String,
    ) {
        response.status = status
        response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        val body =
            mapOf(
                "type" to "about:blank",
                "title" to title,
                "status" to status,
                "detail" to detail,
            )
        objectMapper.writeValue(response.writer, body)
    }

    companion object {
        const val HEADER = "X-Tenant-Slug"
        const val ACTOR_HEADER = "X-Actor"
    }
}
