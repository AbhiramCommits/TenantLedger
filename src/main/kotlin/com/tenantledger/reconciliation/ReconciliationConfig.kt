package com.tenantledger.reconciliation

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.Executor
import java.util.concurrent.Executors

@Configuration
class ReconciliationConfig {
    /**
     * Small fixed pool: reconciliation is CPU/IO heavy and we don't want
     * unbounded concurrent rollups competing for the same partitions.
     */
    @Bean("reconciliationExecutor", destroyMethod = "shutdown")
    fun reconciliationExecutor(): Executor =
        Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "reconcile-worker").apply { isDaemon = true }
        }
}
