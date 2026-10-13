plugins {
	`java-library`
	kotlin("jvm")
}

description = "yappplus domain"

dependencies {
	testImplementation(libs.fixture.monkey.kotlin)
	testImplementation(libs.kotest.assertions.core)
	testImplementation(libs.kotest.runner.junit5)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
