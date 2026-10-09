package com.tenantledger.tenant

import org.springframework.jdbc.datasource.DelegatingDataSource
import java.sql.Connection
import javax.sql.DataSource

/**
 * Wraps the pooled [DataSource] and, on every connection checkout, sets the
 * `app.tenant_id` GUC used by the Postgres RLS policies.
 *
 * When the connection is currently inside an explicit transaction we use
 * `set_config(..., true)` (the SQL form of `SET LOCAL app.tenant_id`), otherwise
 * we set it for the session so it survives into the transaction Spring opens
 * immediately afterwards. Either way every statement executed on this
 * connection is scoped to the tenant in [TenantContext], or to the all-zero
 * sentinel (which matches no rows) when no tenant is set.
 */
class TenantAwareDataSource(
    delegate: DataSource,
) : DelegatingDataSource(delegate) {
    override fun getConnection(): Connection = super.getConnection().also(::applyTenant)

    override fun getConnection(
        username: String,
        password: String,
    ): Connection = super.getConnection(username, password).also(::applyTenant)

    private fun applyTenant(connection: Connection) {
        val tenant = TenantContext.get()?.toString() ?: TenantContext.NONE.toString()
        val isLocalTransaction = !connection.autoCommit
        connection.createStatement().use { statement ->
            statement.execute("SELECT set_config('app.tenant_id', '$tenant', $isLocalTransaction)")
        }
    }
}
