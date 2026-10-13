plugins {
	`java-library`
	kotlin("jvm")
}

description = "yappplus application"

dependencies {
	api(project(":domain"))
	testImplementation(libs.kotest.assertions.core)
	testImplementation(libs.kotest.runner.junit5)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
