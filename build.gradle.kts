import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    kotlin("jvm") version "1.9.25"
    kotlin("plugin.spring") version "1.9.25"
    id("org.springframework.boot") version "3.3.5"
    id("io.spring.dependency-management") version "1.1.6"
    id("org.jlleitschuh.gradle.ktlint") version "12.1.1"
}

group = "com.tenantledger"
version = "0.1.0"
description = "Multi-tenant SaaS ledger & billing service"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.postgresql:postgresql")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Docker Engine 29 rejects the API version docker-java asks for by default.
    systemProperty("api.version", "1.43")
}

ktlint {
    version.set("1.3.1")
    filter {
        exclude { it.file.path.contains("build/") }
    }
}

tasks.register<BootRun>("seed") {
    group = "application"
    description = "Bulk-load synthetic ledger data (see src/main/kotlin/com/tenantledger/seed/SeedRunner.kt)"
    mainClass.set("com.tenantledger.TenantLedgerApplicationKt")
    classpath = sourceSets["main"].runtimeClasspath
    systemProperty("spring.profiles.active", "seed")
    systemProperty("spring.main.web-application-type", "none")
}

tasks.register<BootRun>("reconcile") {
    group = "application"
    description = "Run reconciliation synchronously for all tenants (or --args=\"--tenant=slug\")"
    mainClass.set("com.tenantledger.TenantLedgerApplicationKt")
    classpath = sourceSets["main"].runtimeClasspath
    systemProperty("spring.profiles.active", "reconcile")
    systemProperty("spring.main.web-application-type", "none")
}

tasks.register<BootRun>("bench") {
    group = "application"
    description = "Benchmark index and partition-pruning impact (--args=\"--runs=5\")"
    mainClass.set("com.tenantledger.TenantLedgerApplicationKt")
    classpath = sourceSets["main"].runtimeClasspath
    systemProperty("spring.profiles.active", "bench")
    systemProperty("spring.main.web-application-type", "none")
}
