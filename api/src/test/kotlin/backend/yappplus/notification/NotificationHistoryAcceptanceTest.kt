package backend.yappplus.notification

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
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
import java.sql.Timestamp
import java.time.Instant

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.notification.send-enabled=false",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class NotificationHistoryAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
    private val mapper: tools.jackson.databind.ObjectMapper,
) : BehaviorSpec({
    given("발송 기능이 꺼진 상태에서 Staff 이력 조회") {
        then("인증을 요구하고 20건 커서·오류 코드를 HTTP로 제공한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-history-http','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            val at = Instant.parse("2026-11-02T10:00:00Z")
            try {
                val positions=listOf("PM","DESIGN","ANDROID","IOS","MOBILE","WEB","SERVER","AI_NATIVE")
                val expectedPositions=mutableMapOf<Long,String>()
                val ids = (1..21).map { index ->
                    val position=if(index==1 || index==21)null else positions[(index-2)%positions.size]
                    jdbc.queryForObject("""INSERT INTO notification_jobs
                        (staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at,target_position)
                        VALUES (?,?,?,'이력 알림','ALL_USERS','QUEUED',?,?) RETURNING id""".trimIndent(), Long::class.java,
                        staff, "history-http-$index", "b".repeat(64), Timestamp.from(at),position)!!.also { expectedPositions[it]=position?:"ALL" }
                }
                mvc.perform(get("/api/admin/notifications")).andExpect(status().isUnauthorized)
                mvc.perform(get("/api/admin/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer user-token"))
                    .andExpect(status().isUnauthorized)
                val token = staffAuth.login(StaffLoginCommand("notify-history-http", "secret")).accessToken
                val first = mvc.perform(get("/api/admin/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items.length()").value(20))
                    .andExpect(jsonPath("$.items[0].id").value(ids.last()))
                    .andExpect(jsonPath("$.items[0].status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.items[0].position").value("ALL"))
                    .andExpect(jsonPath("$.items[0].referenceAt").value("2026-11-02T10:00:00Z"))
                    .andReturn()
                val firstItems=mapper.readTree(first.response.contentAsString)["items"]
                (0 until firstItems.size()).map{firstItems[it]["position"].asText()}.toSet() shouldBe (positions+"ALL").toSet()
                (0 until firstItems.size()).forEach{index->val item=firstItems[index];item["position"].asText() shouldBe expectedPositions[item["id"].asLong()]}
                val cursor = mapper.readTree(first.response.contentAsString).get("nextCursor").asText()
                val second = mvc.perform(get("/api/admin/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .param("cursor", cursor))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].position").value("ALL"))
                    .andExpect(jsonPath("$.items[0].id").value(ids.first()))
                    .andReturn()
                mapper.readTree(second.response.contentAsString).get("nextCursor").isNull shouldBe true
                mvc.perform(get("/api/admin/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .param("cursor", "invalid"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_HISTORY_CURSOR"))
            } finally {
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
