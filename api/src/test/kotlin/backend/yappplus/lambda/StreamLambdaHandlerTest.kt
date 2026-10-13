package backend.yappplus.lambda

import com.amazonaws.services.lambda.runtime.ClientContext
import com.amazonaws.services.lambda.runtime.CognitoIdentity
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.LambdaLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class StreamLambdaHandlerTest {
    @Test
    fun `HTTP API v2 event is translated into a Spring MVC response`() {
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
        assertTrue(response.contains("\"statusCode\":404"), response)
    }

    companion object {
        @JvmStatic
        @BeforeAll
        fun disableDatabaseAutoConfiguration() {
            System.setProperty(
                "spring.autoconfigure.exclude",
                listOf(
                    "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                    "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
                    "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
                ).joinToString(","),
            )
        }
    }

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
}
