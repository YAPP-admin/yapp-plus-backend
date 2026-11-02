package backend.yappplus.notification

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserNotificationAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val mapper: tools.jackson.databind.ObjectMapper,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("본인 수신 기록과 다른 사용자의 기록이 있으면") {
        then("HTTP에서 본인 20건 커서·날짜를 제공하고 인증과 커서 오류를 구분한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-list-http',crypt('secret',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('목록 HTTP','+821099998911','APPLE','notify-list-http-user') RETURNING id""".trimIndent(), Long::class.java)!!
            val other = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('타인 HTTP','+821099998912','APPLE','notify-list-http-other') RETURNING id""".trimIndent(), Long::class.java)!!
            val token = "notify-list-user-token"
            val otherToken = "notify-list-other-token"
            val at = Instant.parse("2026-11-01T15:00:00Z")
            try {
                listOf(user to token, other to otherToken).forEach { (id, access) ->
                    jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                        VALUES (?,?,?,?,?,?)""".trimIndent(), UUID.randomUUID(), id, hash(access), hash("refresh-$access"),
                        Timestamp.from(Instant.now().plusSeconds(3600)), Timestamp.from(Instant.now().plusSeconds(86400)))
                }
                (1..21).forEach { index ->
                    val job = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                        VALUES (?,?,?,?,'ALL_USERS','NO_DEVICES',?) RETURNING id""".trimIndent(), Long::class.java,
                        staff, "list-http-$index", "d".repeat(64), "알림 $index", Timestamp.from(at))!!
                    jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?)", job, user, Timestamp.from(at))
                }
                val otherJob = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                    VALUES (?,?,?,'타인 알림','ALL_USERS','FAILED',?) RETURNING id""".trimIndent(), Long::class.java,
                    staff, "list-http-other", "e".repeat(64), Timestamp.from(at))!!
                jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?)", otherJob, other, Timestamp.from(at))

                val path = "/api/users/me/notifications"
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                    .andExpect(status().isUnauthorized)
                val staffToken = staffAuth.login(StaffLoginCommand("notify-list-http", "secret")).accessToken
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isUnauthorized)
                val firstResponse = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items.length()").value(20))
                    .andExpect(jsonPath("$.items[0].sentDate").value("2026-11-02"))
                    .andReturn().response.contentAsString
                val first = mapper.readTree(firstResponse)
                firstResponse.contains("타인 알림") shouldBe false
                val cursor = first.get("nextCursor").asText()
                mvc.perform(get(path).param("cursor", cursor).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.nextCursor").value(null))
                mvc.perform(get(path).param("cursor", cursor).header(HttpHeaders.AUTHORIZATION, "Bearer $otherToken"))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_USER_NOTIFICATION_CURSOR"))
                mvc.perform(get(path).param("cursor", "broken!").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_USER_NOTIFICATION_CURSOR"))
                jdbc.update("UPDATE users SET deleted_at=? WHERE id=?", Timestamp.from(Instant.now()), user)
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isUnauthorized)
            } finally {
                jdbc.update("DELETE FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id IN (?,?)", user, other)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM users WHERE id IN (?,?)", user, other)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})

private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
