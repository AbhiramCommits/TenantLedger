package com.tenantledger.tenant

/**
 * Actor (end user / integration) for the current request, taken from the
 * optional X-Actor header. Used to populate the append-only audit trail.
 */
object ActorContext {

    private val holder = ThreadLocal<String>()

    fun set(actor: String?) {
        if (actor.isNullOrBlank()) holder.remove() else holder.set(actor)
    }

    fun get(): String = holder.get() ?: "system"

    fun clear() {
        holder.remove()
    }
}
