plugins {
	kotlin("jvm")
	kotlin("plugin.spring")
	id("org.springframework.boot")
	id("io.spring.dependency-management")
}

description = "yappplus api"

dependencies {
	implementation(project(":application"))
	runtimeOnly(project(":infra"))
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	implementation(libs.springdoc.openapi.webmvc.ui)
	implementation("tools.jackson.module:jackson-module-kotlin")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework:spring-jdbc")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation(libs.kotest.assertions.core)
	testImplementation(libs.kotest.extensions.spring)
	testImplementation(libs.kotest.runner.junit5)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
