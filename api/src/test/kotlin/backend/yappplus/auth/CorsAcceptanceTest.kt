package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.user.application.MemberApprovalQueryPort
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import java.time.Instant
import java.util.UUID
import tools.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.hamcrest.Matchers.containsString
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

private const val ALLOWED_CORS_ORIGINS =
    "http://localhost:3000,http://localhost:3001,http://localhost:3002,http://localhost:3003,http://localhost:3004,https://yapp-plus-web.vercel.app,https://yapp-plus-admin.vercel.app"

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.cors-allowed-origins=$ALLOWED_CORS_ORIGINS",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, CorsApprovalFixture::class)
@ApplyExtension(SpringExtension::class)
internal class CorsAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val sessions: SessionPort,
    private val mapper: ObjectMapper,
) : FunSpec({
    val allowedOrigins = ALLOWED_CORS_ORIGINS.split(',')

    val web = "https://yapp-plus-web.vercel.app"

    fun sessionFor(subject: String, now: Instant = Instant.now()): backend.yappplus.auth.application.SessionTokens {
        val userId = jdbc.queryForObject(
            "INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('CORS 테스트',?,'GOOGLE',?) RETURNING id",
            Long::class.java, "+821055000" + when (subject) {
                "pending" -> "101"
                "unavailable" -> "102"
                else -> "103"
            }, "$subject-${UUID.randomUUID()}",
        )!!
        return sessions.issue(userId, now)
    }

    test("허용 Origin의 사용자와 운영진 인증 실패 응답에 CORS 헤더를 포함한다") {
        listOf(
            "/api/users/me" to "AUTHENTICATION_FAILED",
            "/api/admin/generations" to "STAFF_AUTHENTICATION_FAILED",
        ).forEach { (path, code) ->
            mockMvc.perform(get(path).header(HttpHeaders.ORIGIN, web))
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, web))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
        }
        mockMvc.perform(get("/api/users/me").header(HttpHeaders.ORIGIN, "http://localhost:3005"))
            .andExpect(status().isForbidden)
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
    }

    test("회원 승인 필요와 승인 확인 장애 응답에도 허용 Origin의 CORS 헤더를 포함한다") {
        listOf(
            Triple("pending", 403, "MEMBER_APPROVAL_REQUIRED"),
            Triple("unavailable", 503, "MEMBER_APPROVAL_CHECK_UNAVAILABLE"),
        ).forEach { (subject, httpStatus, code) ->
            val session = sessionFor(subject)
            mockMvc.perform(get("/api/generations").header(HttpHeaders.ORIGIN, web)
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${session.accessToken}"))
                .andExpect(status().`is`(httpStatus))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, web))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
        }
    }

    test("브라우저 Origin의 만료 access token 요청은 401 이후 갱신한 토큰으로 재호출할 수 있다") {
        val session = sessionFor("expired", Instant.now().minusSeconds(7200))
        fun profile(token: String) = mockMvc.perform(
            get("/api/users/me").header(HttpHeaders.ORIGIN, web).header(HttpHeaders.AUTHORIZATION, "Bearer $token"),
        ).andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, web))
        profile(session.accessToken).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        val renewed = mockMvc.perform(post("/api/auth/session-renewals")
            .header(HttpHeaders.ORIGIN, web).contentType("application/json")
            .content(mapper.writeValueAsString(mapOf("refreshToken" to session.refreshToken))))
            .andExpect(status().isOk).andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, web))
            .andReturn().response.contentAsString
        profile(mapper.readTree(renewed).path("session").path("accessToken").asString()).andExpect(status().isOk)
    }

    test("등록된 localhost와 웹·어드민 HTTPS origin의 API preflight를 허용한다") {
        allowedOrigins.forEach { origin ->
            mockMvc.perform(
                options("/api/sessions/current-week")
                    .header(HttpHeaders.ORIGIN, origin)
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Content-Type"),
            )
                .andExpect(status().isOk)
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("GET")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("Authorization")))
        }
    }

    test("등록되지 않은 port·loopback·유사 도메인과 HTTP origin의 API preflight를 거부한다") {
        listOf(
            "http://localhost:3005", "http://127.0.0.1:3000",
            "http://yapp-plus-web.vercel.app", "http://yapp-plus-admin.vercel.app",
            "https://yapp-plus-web.vercel.app.evil.example", "https://yapp-plus-admin.vercel.app.evil.example",
        ).forEach { origin ->
            mockMvc.perform(
                options("/api/sessions/current-week")
                    .header(HttpHeaders.ORIGIN, origin)
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"),
            )
                .andExpect(status().isForbidden)
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class CorsApprovalFixture {
    @Bean
    @Primary
    fun corsApprovalQuery(jdbc: JdbcTemplate): MemberApprovalQueryPort = MemberApprovalQueryPort { userId ->
        val subject = jdbc.queryForObject("SELECT oidc_subject FROM users WHERE id=?", String::class.java, userId.value)
        if (subject?.startsWith("unavailable-") == true) throw MemberApprovalCheckUnavailableException()
        null
    }
}
