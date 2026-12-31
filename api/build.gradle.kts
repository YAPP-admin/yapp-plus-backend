import java.util.zip.ZipFile
import org.gradle.api.tasks.bundling.Zip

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
	implementation("com.amazonaws.serverless:aws-serverless-java-container-springboot4:3.0.2")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework:spring-jdbc")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation(libs.kotest.assertions.core)
	testImplementation(libs.kotest.extensions.spring)
	testImplementation(libs.kotest.runner.junit5)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
	maxHeapSize = "1536m"
}

val lambdaZip = tasks.register<Zip>("lambdaZip") {
	group = "build"
	description = "Packages compiled classes, resources, and runtime dependencies for AWS Lambda."
	dependsOn(tasks.named("classes"))

	archiveFileName.set("yappplus-lambda.zip")
	destinationDirectory.set(layout.buildDirectory.dir("distributions"))
	duplicatesStrategy = DuplicatesStrategy.EXCLUDE

	from(sourceSets.main.get().output)
	into("lib") {
		from(configurations.runtimeClasspath)
	}
}

tasks.register("verifyLambdaZip") {
	group = "verification"
	description = "Verifies that the Lambda ZIP uses the AWS Java runtime layout."
	dependsOn("lambdaZip")
	inputs.file(layout.buildDirectory.file("distributions/yappplus-lambda.zip"))

	doLast {
		val archive = inputs.files.singleFile
		ZipFile(archive).use { zip ->
			val entries = zip.entries().asSequence().map { it.name }.toSet()
			check("backend/yappplus/lambda/StreamLambdaHandler.class" in entries) {
				"Lambda handler class is missing from the ZIP root."
			}
			check("backend/yappplus/lambda/TeamPhotoCleanupLambdaHandler.class" in entries) {
				"Team photo cleanup handler is missing from the ZIP root."
			}
			check("backend/yappplus/notification/NotificationDispatchLambdaHandler.class" in entries) {
				"Notification dispatch handler is missing from the ZIP root."
			}
			check(entries.any { it.startsWith("lib/aws-serverless-java-container-springboot4-3.0.2") }) {
				"Spring Boot 4 Lambda adapter is missing from lib/."
			}
			check(entries.any { it.startsWith("lib/infra-") }) {
				"The infra runtime module is missing from lib/."
			}
			check(entries.any { it.startsWith("lib/crac-") }) {
				"CRaC runtime support is missing from the Lambda ZIP."
			}
			check(entries.none { it.startsWith("BOOT-INF/") }) {
				"Lambda ZIP must not rely on the Spring Boot fat-JAR BOOT-INF layout."
			}
		}
	}
}
