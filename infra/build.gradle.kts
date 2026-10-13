import org.gradle.api.tasks.JavaExec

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
	runtimeOnly("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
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

tasks.register<JavaExec>("flywayMigrate") {
	group = "database"
	description = "Applies forward-only Flyway migrations using externally supplied credentials."
	classpath = sourceSets.main.get().runtimeClasspath
	mainClass.set("backend.yappplus.migration.FlywayMigrationMainKt")
}
