package backend.yappplus.lambda

import com.fasterxml.jackson.databind.json.JsonMapper
import com.amazonaws.services.lambda.runtime.ClientContext
import com.amazonaws.services.lambda.runtime.CognitoIdentity
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.LambdaLogger
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.webjars.WebJarVersionLocator
import org.testcontainers.postgresql.PostgreSQLContainer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64

class StreamLambdaHandlerTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    val propertyNames = listOf(
        "spring.profiles.active",
        "spring.datasource.url",
        "spring.datasource.username",
        "spring.datasource.password",
        "spring.datasource.hikari.maximum-pool-size",
        "yappplus.oidc.enabled",
        "yappplus.client.cors-allowed-origins",
        "yappplus.post.storage.bucket",
    )

    beforeSpec {
        postgres.start()
        System.setProperty("spring.profiles.active", "db,lambda")
        System.setProperty("spring.datasource.url", postgres.jdbcUrl)
        System.setProperty("spring.datasource.username", postgres.username)
        System.setProperty("spring.datasource.password", postgres.password)
        System.setProperty("spring.datasource.hikari.maximum-pool-size", "2")
        System.setProperty("yappplus.oidc.enabled", "false")
        System.setProperty("yappplus.client.cors-allowed-origins", "https://web.example.test")
        System.setProperty("yappplus.post.storage.bucket", "yappplus-test-images")
    }

    afterSpec {
        postgres.stop()
        propertyNames.forEach(System::clearProperty)
    }

    test("HTTP API v2 이벤트를 Spring MVC 응답으로 변환한다") {
        val input = ByteArrayInputStream(
            """
            {
              "version": "2.0",
              "routeKey": "${'$'}default",
              "rawPath": "/missing",
              "rawQueryString": "",
              "headers": {
                "host": "example.execute-api.ap-northeast-2.amazonaws.com",
                "x-forwarded-proto": "https"
              },
              "requestContext": {
                "accountId": "anonymous",
                "apiId": "test-api",
                "domainName": "example.execute-api.ap-northeast-2.amazonaws.com",
                "domainPrefix": "example",
                "http": {
                  "method": "GET",
                  "path": "/missing",
                  "protocol": "HTTP/1.1",
                  "sourceIp": "127.0.0.1",
                  "userAgent": "JUnit"
                },
                "requestId": "test-request",
                "routeKey": "${'$'}default",
                "stage": "${'$'}default",
                "time": "01/Jan/2026:00:00:00 +0000",
                "timeEpoch": 1767225600000
              },
              "isBase64Encoded": false
            }
            """.trimIndent().toByteArray(),
        )
        val output = ByteArrayOutputStream()

        StreamLambdaHandler().handleRequest(input, output, TestContext)

        val response = output.toString(Charsets.UTF_8)
        response shouldContain "\"statusCode\":404"
    }

    test("HTTP API v2의 인증 필터 401 응답에 허용 Origin을 전달한다") {
        val input = ByteArrayInputStream(
            """
            {
              "version": "2.0",
              "routeKey": "${'$'}default",
              "rawPath": "/api/users/me",
              "rawQueryString": "",
              "headers": {
                "host": "example.execute-api.ap-northeast-2.amazonaws.com",
                "x-forwarded-proto": "https",
                "origin": "https://web.example.test"
              },
              "requestContext": {
                "accountId": "anonymous",
                "apiId": "test-api",
                "domainName": "example.execute-api.ap-northeast-2.amazonaws.com",
                "domainPrefix": "example",
                "http": {
                  "method": "GET",
                  "path": "/api/users/me",
                  "protocol": "HTTP/1.1",
                  "sourceIp": "127.0.0.1",
                  "userAgent": "JUnit"
                },
                "requestId": "test-request",
                "routeKey": "${'$'}default",
                "stage": "${'$'}default",
                "time": "01/Jan/2026:00:00:00 +0000",
                "timeEpoch": 1767225600000
              },
              "isBase64Encoded": false
            }
            """.trimIndent().toByteArray(),
        )
        val output = ByteArrayOutputStream()

        StreamLambdaHandler().handleRequest(input, output, TestContext)

        val response = output.toString(Charsets.UTF_8)
        response shouldContain "\"statusCode\":401"
        response.lowercase() shouldContain "access-control-allow-origin"
        response shouldContain "https://web.example.test"
        response shouldContain "AUTHENTICATION_FAILED"
    }

    test("Swagger 정적 자산의 원본 바이트를 HTTP API v2 응답으로 전달한다") {
        val mapper = JsonMapper.builder().build()
        val locator = WebJarVersionLocator()

        listOf("swagger-ui-bundle.js", "swagger-ui-standalone-preset.js", "swagger-ui.css").forEach { filename ->
            val path = "/swagger-ui/$filename"
            val input = ByteArrayInputStream(
                """
                {
                  "version": "2.0",
                  "routeKey": "${'$'}default",
                  "rawPath": "$path",
                  "rawQueryString": "",
                  "headers": {
                    "host": "example.execute-api.ap-northeast-2.amazonaws.com",
                    "x-forwarded-proto": "https"
                  },
                  "requestContext": {
                    "accountId": "anonymous",
                    "apiId": "test-api",
                    "domainName": "example.execute-api.ap-northeast-2.amazonaws.com",
                    "domainPrefix": "example",
                    "http": {
                      "method": "GET",
                      "path": "$path",
                      "protocol": "HTTP/1.1",
                      "sourceIp": "127.0.0.1",
                      "userAgent": "JUnit"
                    },
                    "requestId": "test-request",
                    "routeKey": "${'$'}default",
                    "stage": "${'$'}default",
                    "time": "01/Jan/2026:00:00:00 +0000",
                    "timeEpoch": 1767225600000
                  },
                  "isBase64Encoded": false
                }
                """.trimIndent().toByteArray(),
            )
            val output = ByteArrayOutputStream()

            StreamLambdaHandler().handleRequest(input, output, TestContext)

            val response = mapper.readTree(output.toByteArray())
            response.path("statusCode").asInt() shouldBe 200
            check(response.path("isBase64Encoded").asBoolean()) {
                "$filename was not encoded as binary: ${response.path("multiValueHeaders")}"
            }
            val actual = Base64.getDecoder().decode(response.path("body").asText())
            val resourcePath = requireNotNull(locator.fullPath("swagger-ui", filename))
            val expected = requireNotNull(javaClass.classLoader.getResourceAsStream(resourcePath)).use { it.readBytes() }
            actual.contentEquals(expected) shouldBe true
        }
    }

})

private object TestContext : Context {
    override fun getAwsRequestId() = "test-request"
    override fun getLogGroupName() = "test-log-group"
    override fun getLogStreamName() = "test-log-stream"
    override fun getFunctionName() = "test-function"
    override fun getFunctionVersion() = "1"
    override fun getInvokedFunctionArn() = "test-function-arn"
    override fun getIdentity(): CognitoIdentity? = null
    override fun getClientContext(): ClientContext? = null
    override fun getRemainingTimeInMillis() = 30_000
    override fun getMemoryLimitInMB() = 1_024
    override fun getLogger() = object : LambdaLogger {
        override fun log(message: String) = Unit
        override fun log(message: ByteArray) = Unit
    }
}
