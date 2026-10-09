package com.tenantledger.tenant

import java.util.UUID

/**
 * Holds the tenant id for the current request/thread. The value is always
 * sourced from the resolved X-Tenant-Slug header and never from a request body.
 */
object TenantContext {

    /** Sentinel used to guarantee the RLS GUC is always a well-formed uuid. */
    val NONE: UUID = UUID.fromString("00000000-0000-0000-0000-000000000000")

    private val holder = ThreadLocal<UUID?>()

    fun set(tenantId: UUID?) {
        holder.set(tenantId)
    }

    fun get(): UUID? = holder.get()

    fun require(): UUID = holder.get() ?: throw IllegalStateException("No tenant in context")

    fun clear() {
        holder.remove()
    }
}
