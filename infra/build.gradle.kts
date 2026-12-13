import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.testing.Test

plugins {
	`java-library`
	kotlin("jvm")
	kotlin("plugin.spring")
	kotlin("plugin.jpa")
}

description = "yappplus infrastructure"

dependencies {
	implementation(project(":application"))
	implementation(project(":domain"))
	implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("com.nimbusds:nimbus-jose-jwt:10.4")
	implementation("tools.jackson.core:jackson-databind")
	implementation("tools.jackson.module:jackson-module-kotlin")
	implementation(platform("software.amazon.awssdk:bom:2.56.0"))
	implementation("software.amazon.awssdk:s3")
	implementation("software.amazon.awssdk:kms")
	implementation("software.amazon.awssdk:secretsmanager")
	implementation("software.amazon.awssdk:url-connection-client")
	implementation("com.google.firebase:firebase-admin:9.11.0")
	// Match the Firebase Admin SDK transport serializer for actual payload byte accounting.
	implementation("com.google.http-client:google-http-client-jackson2:2.2.0")
	runtimeOnly("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
	runtimeOnly("org.crac:crac")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.postgresql:postgresql")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation(libs.fixture.monkey.kotlin)
	testImplementation(libs.kotest.assertions.core)
	testImplementation(libs.kotest.extensions.spring)
	testImplementation(libs.kotest.runner.junit5)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

allOpen {
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}

tasks.named<Test>("test") {
	val shard = providers.gradleProperty("infraTestShard").orNull ?: return@named
	val attendanceAndMembership = listOf("attendance", "auth", "session", "testing", "user")
		.map { "backend/yappplus/$it/**" }

	// Filter candidate class files so nested Spring configurations stay with their Kotest specs.
	when (shard) {
		"attendance-and-membership" -> include(attendanceAndMembership)
		"remaining" -> exclude(attendanceAndMembership)
		else -> error("Unknown infrastructure test shard: $shard")
	}
}

tasks.register<JavaExec>("flywayMigrate") {
	group = "database"
	description = "Applies forward-only Flyway migrations using externally supplied credentials."
	classpath = sourceSets.main.get().runtimeClasspath
	mainClass.set("backend.yappplus.migration.FlywayMigrationMainKt")
	environment("FLYWAY_OPERATION", "MIGRATE")
}

tasks.register<JavaExec>("flywayCheck") {
	group = "database"
	description = "Validates applied Flyway migrations and fails when pending migrations exist."
	classpath = sourceSets.main.get().runtimeClasspath
	mainClass.set("backend.yappplus.migration.FlywayMigrationMainKt")
	environment("FLYWAY_OPERATION", "CHECK")
}
