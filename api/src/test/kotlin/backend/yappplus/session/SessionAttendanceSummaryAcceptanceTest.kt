package backend.yappplus.session

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class SessionAttendanceSummaryAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    val start = Instant.parse("2150-01-03T05:00:00Z")
    fun isolated(action: (SummaryFixture) -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { tx ->
        try {
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21501,'요약 테스트','2150-01-01','2150-06-30') RETURNING id", Long::class.java)!!
            val regular = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'정규 테스트','REGULAR',?,?,'장소') RETURNING id",
                Long::class.java, generation, Timestamp.from(start), Timestamp.from(start.plusSeconds(14400)))!!
            val team = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'팀 테스트','TEAM',?,?) RETURNING id",
                Long::class.java, generation, Timestamp.from(start.plusSeconds(604800)), Timestamp.from(start.plusSeconds(619200)))!!
            val members = (1..6).map { index ->
                val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id", Long::class.java,
                    "요약 회원$index", "+82105555${index.toString().padStart(4, '0')}", UUID.randomUUID().toString())!!
                jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
            }
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('summary-staff',crypt('test-only',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
            val token = "summary-test-${UUID.randomUUID()}"
            val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            jdbc.update("INSERT INTO staff_sessions(session_id,staff_id,access_token_hash,created_at) VALUES (?,?,?,now())", UUID.randomUUID(), staff, hash)
            action(SummaryFixture(generation, regular, team, members, token))
        } finally { tx.setRollbackOnly() }
    }
    fun report(f: SummaryFixture, session: Long, member: Long, type: String) {
        jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,?,?,?)",
            f.generation, session, member, type, "테스트 보고", Timestamp.from(start.minusSeconds(3600)))
    }
    fun list(f: SummaryFixture, type: String) = mvc.perform(get("/api/admin/generations/${f.generation}/sessions").queryParam("type", type)
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
        .andExpect(status().isOk)

    given("유형별 시작 상태와 독립적인 출결 요약") {
        then("출석 전 보고는 종류와 반복을 합쳐 제출자 한 명씩 집계하고 출결 수는 0을 유지한다") {
            isolated { f ->
                report(f, f.regular, f.members[0], "LATE")
                report(f, f.regular, f.members[0], "LATE")
                report(f, f.regular, f.members[0], "EARLY_LEAVE")
                report(f, f.regular, f.members[1], "ABSENT")
                report(f, f.team, f.members[2], "ABSENT")
                list(f, "REGULAR").andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.totalCount").value(0))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.lateCount").value(0))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.reportCount").value(2))
                list(f, "TEAM").andExpect(jsonPath("$.sessions[0].attendanceSummary.reportCount").value(1))
            }
        }

        then("REGULAR의 코드 없는 수동 판정은 인원을 표시하고 코드 발급 후에만 STARTED가 된다") {
            isolated { f ->
                mvc.perform(patch("/api/admin/generations/${f.generation}/sessions/${f.regular}/attendance/${f.members[0]}")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}").contentType(MediaType.APPLICATION_JSON)
                    .content("""{"status":"PRESENT","checkedInAt":"2150-01-03T05:00:30Z","reason":"수동 처리"}"""))
                    .andExpect(status().isOk)
                list(f, "REGULAR").andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.totalCount").value(6))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.presentCount").value(1))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.undecidedCount").value(5))
                mvc.perform(post("/api/admin/generations/${f.generation}/sessions/${f.regular}/attendance-code")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                list(f, "REGULAR").andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("STARTED"))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.presentCount").value(1))
            }
        }

        then("TEAM은 미정 행만 있으면 미시작이지만 판정 후 시작하며 지각과 보고를 중복 없이 집계한다") {
            isolated { f ->
                f.members.forEach { member -> jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status) VALUES (?,?,?,'UNDECIDED')", f.generation, f.team, member) }
                list(f, "TEAM").andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.undecidedCount").value(6))
                listOf("PRESENT", "LATE_ONE_HOUR", "LATE_THREE_HOUR").forEachIndexed { index, state ->
                    jdbc.update("UPDATE attendance_records SET presence_status=?,checked_in_at=?,verification_method='STAFF' WHERE session_id=? AND membership_id=?",
                        state, Timestamp.from(start.plusSeconds(604800L + listOf(30L, 1800L, 7200L)[index])), f.team, f.members[index])
                }
                jdbc.update("UPDATE attendance_records SET presence_status='ABSENT' WHERE session_id=? AND membership_id=?", f.team, f.members[3])
                repeat(3) { report(f, f.team, f.members[0], "LATE") }
                report(f, f.team, f.members[0], "EARLY_LEAVE")
                report(f, f.team, f.members[1], "ABSENT")
                list(f, "TEAM").andExpect(jsonPath("$.totalCount").value(1))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("STARTED"))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.totalCount").value(6))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.presentCount").value(1))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.lateCount").value(2))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.absentCount").value(1))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.undecidedCount").value(2))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.reportCount").value(2))
            }
        }

        then("집계가 없어도 두 필드를 0으로 제공하고 기존 인증과 필터 오류를 유지한다") {
            isolated { f ->
                list(f, "REGULAR").andExpect(jsonPath("$.sessions[0].attendanceSummary.lateCount").value(0))
                    .andExpect(jsonPath("$.sessions[0].attendanceSummary.reportCount").value(0))
                mvc.perform(get("/api/admin/generations/${f.generation}/sessions"))
                    .andExpect(status().isUnauthorized)
                mvc.perform(get("/api/admin/generations/${f.generation}/sessions").queryParam("type", "UNKNOWN")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
                    .andExpect(status().isBadRequest)
                mvc.perform(get("/api/admin/generations/9223372036854775807/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
                    .andExpect(status().isNotFound)
            }
        }
    }
})

private data class SummaryFixture(val generation: Long, val regular: Long, val team: Long, val members: List<Long>, val token: String)
