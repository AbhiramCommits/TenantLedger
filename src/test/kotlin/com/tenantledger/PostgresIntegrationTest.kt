package com.tenantledger

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer

/**
 * Boots the full application against a throwaway Postgres 16 container.
 *
 * The container's superuser ("tl") is used by Flyway (migration owner) while the
 * runtime pool connects as the non-superuser RLS role "tenantledger_app".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class PostgresIntegrationTest {
    companion object {
        @JvmStatic
        @Suppress("DEPRECATION")
        val postgres: PostgreSQLContainer<*> =
            PostgreSQLContainer("postgres:16")
                .withDatabaseName("tenantledger")
                .withUsername("tl")
                .withPassword("tl")
                .apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { "tenantledger_app" }
            registry.add("spring.datasource.password") { "tenantledger_app" }
            registry.add("spring.flyway.url") { postgres.jdbcUrl }
            registry.add("spring.flyway.user") { postgres.username }
            registry.add("spring.flyway.password") { postgres.password }
        }
    }
}
