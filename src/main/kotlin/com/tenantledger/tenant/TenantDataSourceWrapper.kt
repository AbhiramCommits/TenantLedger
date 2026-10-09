package com.tenantledger.tenant

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.stereotype.Component
import javax.sql.DataSource

/**
 * Replaces the auto-configured primary `dataSource` bean with a
 * [TenantAwareDataSource] so all JdbcTemplate/repository access is tenant scoped.
 */
@Component
class TenantDataSourceWrapper : BeanPostProcessor {
    override fun postProcessAfterInitialization(
        bean: Any,
        beanName: String,
    ): Any {
        if (beanName == "dataSource" && bean is DataSource && bean !is TenantAwareDataSource) {
            return TenantAwareDataSource(bean)
        }
        return bean
    }
}
