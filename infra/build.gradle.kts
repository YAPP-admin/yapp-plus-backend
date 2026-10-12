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
	implementation("org.flywaydb:flyway-core")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
}

allOpen {
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}
