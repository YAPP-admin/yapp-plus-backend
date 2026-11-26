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
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AttendanceReportReasonAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val transactions: PlatformTransactionManager,
) : BehaviorSpec({
    var user = 0L
    var membership = 0L
    var generation = 0L
    var session = 0L
    var token = ""
    beforeSpec {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val saturday = today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
        val starts = saturday.atTime(15, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant()
        generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES(99641,'사유 검증',?,?) RETURNING id", Long::class.java, today.minusDays(7), saturday.plusDays(7))!!
        user = users.create("보고 사유 회원", "+821099664101", OidcIdentity(OidcProvider.KAKAO,"report-reason-http",null)).id
        jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=CURRENT_TIMESTAMP WHERE user_id=?", user)
        membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at) SELECT user_id,id,?,'PLAYER','PLAYER',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP FROM members WHERE user_id=? RETURNING id", Long::class.java, generation,user)!!
        session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES(?,'보고 대상','TEAM',?,?) RETURNING id", Long::class.java, generation,Timestamp.from(starts),Timestamp.from(starts.plusSeconds(10800)))!!
        token = sessions.issue(user, Instant.now()).accessToken
    }
    afterSpec {
        jdbc.update("DELETE FROM attendance_event_log WHERE membership_id=?",membership)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE membership_id=?",membership)
        jdbc.update("DELETE FROM memberships WHERE id=?",membership)
        jdbc.update("DELETE FROM members WHERE user_id=?",user)
        jdbc.update("DELETE FROM auth_sessions WHERE user_id=?",user)
        jdbc.update("DELETE FROM users WHERE id=?",user)
        jdbc.update("DELETE FROM sessions WHERE id=?",session)
        jdbc.update("DELETE FROM generations WHERE id=?",generation)
    }
    given("시작 전 PLAYER의 지각·조퇴·결석 사전 보고") {
        then("2·30자와 30 이모지 및 앞뒤 공백을 원문 그대로 저장한다") {
            listOf("LATE","EARLY_LEAVE","ABSENT").forEach { type ->
                listOf("사유","가".repeat(30),"😀".repeat(30)," 사유 ").forEach { reason ->
                    TransactionTemplate(transactions).executeWithoutResult { tx ->
                        tx.setRollbackOnly()
                        mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                            .contentType("application/json").content("""{"type":"$type","reason":"$reason"}"""))
                            .andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(session))
                        jdbc.queryForObject(
                            "SELECT reason FROM active_attendance_report_submissions WHERE membership_id=?",
                            String::class.java, membership,
                        ) shouldBe reason
                    }
                }
            }
        }
        then("기존 null 사유는 조회할 수 있고 새 등록이 원본을 수정하지 않는다") {
            TransactionTemplate(transactions).executeWithoutResult { tx ->
                tx.setRollbackOnly()
                jdbc.update(
                    """INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at)
                       VALUES(?,?,?,'LATE',NULL,CURRENT_TIMESTAMP)""",
                    generation, session, membership,
                )
                mvc.perform(get("/api/attendance-reports/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.type").value("LATE"))
                    .andExpect(jsonPath("$.reason").value(null as Any?))
                mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType("application/json").content("""{"type":"LATE","reason":"사유"}"""))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_ALREADY_EXISTS"))
                jdbc.queryForObject(
                    "SELECT count(*) FROM attendance_report_submissions WHERE membership_id=? AND reason IS NULL",
                    Int::class.java, membership,
                ) shouldBe 1
            }
        }
        then("누락·null·비문자열·범위·저장 불가 Unicode는 400이며 DB에 추가하지 않는다") {
            val before = jdbc.queryForObject("SELECT count(*) FROM attendance_report_submissions WHERE membership_id=?",Int::class.java,membership)
            val reasons = listOf("null","3","true","[]","{}","\"\"","\" \"","\"가\"","\"${"가".repeat(31)}\"","\"${"😀".repeat(31)}\"","\"\\u0000가\"","\"\\uD800가\"","\"가\\uDC00\"")
            val bodies = reasons.map { """{"type":"LATE","reason":$it}""" } + """{"type":"LATE"}"""
            bodies.forEach { body ->
                mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                    .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REPORT"))
                    .andExpect(jsonPath("$.message").value("출결 보고 요청이 올바르지 않습니다."))
            }
            jdbc.queryForObject("SELECT count(*) FROM attendance_report_submissions WHERE membership_id=?",Int::class.java,membership) shouldBe before
        }
        then("인증 없는 요청은 사유 검증보다 먼저 401로 차단한다") {
            mvc.perform(post("/api/attendance-reports").contentType("application/json").content("""{"type":"LATE","reason":null}"""))
                .andExpect(status().isUnauthorized)
        }
    }
})
