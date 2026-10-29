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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.notification.send-enabled=true",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class NotificationAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
    private val mapper: tools.jackson.databind.ObjectMapper,
) : BehaviorSpec({
    given("Staff 인증과 미래 예약 요청이 있으면") {
        then("HTTP에서 예약 생성·멱등 재시도·취소를 제공한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-http',crypt('secret',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
            try {
                val token = staffAuth.login(StaffLoginCommand("notify-http", "secret")).accessToken
                val body = """{"content":"테스트 알림","targetRole":"ALL_USERS","position":"ALL","scheduledAt":"2040-01-01T10:00:00+09:00"}"""
                mvc.perform(post("/api/admin/notifications").contentType("application/json").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isUnauthorized)
                val first = mvc.perform(post("/api/admin/notifications").contentType("application/json")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isAccepted).andExpect(jsonPath("$.status").value("SCHEDULED"))
                    .andReturn()
                val id = mapper.readTree(first.response.contentAsString).get("id").asLong()
                mvc.perform(post("/api/admin/notifications").contentType("application/json")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isAccepted).andExpect(jsonPath("$.id").value(id))
                mvc.perform(post("/api/admin/notifications/$id/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNoContent)
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, id) shouldBe "CANCELED"
            } finally {
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
