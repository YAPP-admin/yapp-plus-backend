plugins {
	`java-library`
	kotlin("jvm")
}

description = "yappplus application"

dependencies {
	api(project(":domain"))
}
