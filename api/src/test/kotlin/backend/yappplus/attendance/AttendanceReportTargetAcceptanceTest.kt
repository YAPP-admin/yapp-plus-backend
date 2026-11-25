package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    "spring.datasource.hikari.connection-init-sql=SET TIME ZONE 'UTC'",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AttendanceReportTargetAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val transactions: PlatformTransactionManager,
    private val json: ObjectMapper,
) : BehaviorSpec({
    var generation = 0L
    var user = 0L
    var membership = 0L
    var first = 0L
    var second = 0L
    var token = ""
    val zone = ZoneId.of("Asia/Seoul")

    beforeSpec {
        val today = LocalDate.now(zone)
        val now = Instant.now()
        generation = jdbc.queryForObject(
            "INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99441,'대상 검증',?,?) RETURNING id",
            Long::class.java, today.minusDays(1), today.plusDays(10),
        )!!
        user = users.create("대상 회원", "+821099441001", OidcIdentity(OidcProvider.KAKAO, "report-target-${UUID.randomUUID()}", null)).id
        jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=CURRENT_TIMESTAMP WHERE user_id=?", user)
        membership = jdbc.queryForObject(
            "INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at) SELECT user_id,id,?,'PLAYER','PLAYER',now(),now() FROM members WHERE user_id=? RETURNING id",
            Long::class.java, generation, user,
        )!!
        first = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'가까운 팀 세션','TEAM',?,?) RETURNING id",
            Long::class.java, generation, Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)),
        )!!
        second = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'나중 팀 세션','TEAM',?,?) RETURNING id",
            Long::class.java, generation, Timestamp.from(now.plusSeconds(48 * 3600)), Timestamp.from(now.plusSeconds(49 * 3600)),
        )!!
        token = sessions.issue(user, now).accessToken
    }

    afterSpec {
        jdbc.update("DELETE FROM attendance_event_log WHERE membership_id=?", membership)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE membership_id=?", membership)
        jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
        jdbc.update("DELETE FROM memberships WHERE id=?", membership)
        jdbc.update("DELETE FROM members WHERE user_id=?", user)
        jdbc.update("DELETE FROM users WHERE id=?", user)
        jdbc.update("DELETE FROM sessions WHERE generation_id=?", generation)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }

    fun request(body: String = """{"type":"LATE","reason":"세션 대상 확인"}""") =
        mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .contentType("application/json").content(body))

    given("승인된 현재 기수 회원의 홈과 사전 보고") {
        then("홈 GET이 선택한 가까운 세션과 보고 POST의 응답·저장 대상이 같다") {
            val home = mvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(first))
                .andReturn().response.contentAsString
            json.readTree(home).path("session").path("sessionId").longValue() shouldBe first
            request().andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(first))
            jdbc.queryForObject("SELECT session_id FROM attendance_report_submissions WHERE membership_id=? ORDER BY id DESC LIMIT 1", Long::class.java, membership) shouldBe first
            jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE session_id=? AND membership_id=?", Long::class.java, second, membership) shouldBe 0L
        }

        then("활동 기수가 없으면 404, 복수이면 409를 현재 PLAYER 검사보다 먼저 반환한다") {
            val tx = TransactionTemplate(transactions)
            tx.executeWithoutResult { status ->
                try {
                    jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", membership)
                    jdbc.update("UPDATE generations SET activity_ended_at=activity_started_at WHERE id=?", generation)
                    request().andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("ATTENDANCE_SESSION_NOT_FOUND"))
                } finally { status.setRollbackOnly() }
            }
            tx.executeWithoutResult { status ->
                try {
                    jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", membership)
                    jdbc.execute("ALTER TABLE generations DROP CONSTRAINT ex_generations_activity_period_overlap")
                    jdbc.update("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) SELECT 99442,'중복 기수',activity_started_at,activity_ended_at FROM generations WHERE id=?", generation)
                    request().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_SESSION_CONFLICT"))
                } finally { status.setRollbackOnly() }
            }
        }

        then("현재 기수 PLAYER가 아니면 403을 반환하고 보고를 저장하지 않는다") {
            TransactionTemplate(transactions).executeWithoutResult { status ->
                try {
                    jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", membership)
                    val before = jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE membership_id=?", Long::class.java, membership)
                    request().andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_NOT_ELIGIBLE"))
                    jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE membership_id=?", Long::class.java, membership) shouldBe before
                } finally { status.setRollbackOnly() }
            }
        }
    }
})
