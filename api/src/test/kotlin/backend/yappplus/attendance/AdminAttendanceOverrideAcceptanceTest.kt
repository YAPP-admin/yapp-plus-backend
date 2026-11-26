package backend.yappplus.attendance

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
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import java.security.MessageDigest
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, ManualAttendanceHttpConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceOverrideAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc, private val jdbc: JdbcTemplate, private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("실제 출석 시각이 없는 마감된 결석 기록") {
        then("운영진의 상태 단독 출석 정정은 시각 합성 없이 성공한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"status":"PRESENT"}"""))
                    .andExpect(status().isOk)
                mvc.perform(get(f.listPath).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].status").value("PRESENT"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(0))
                    .andExpect(jsonPath("$.items[0].checkedInAt").value(null as Any?))
            }
        }
        then("모든 수동 구간은 시각 없이 확정되고 사용자 점수와 관리자 통계가 일치한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                val expected = mapOf("LATE_ONE_HOUR" to -10, "LATE_THREE_HOUR" to -14,
                    "EARLY_LEAVE_ONE_HOUR" to -10, "EARLY_LEAVE_THREE_HOUR" to -14,
                    "EARLY_LEAVE" to -10, "ABSENT" to -20, "EXCUSED_ABSENCE" to 0, "PRESENT" to 0)
                expected.forEach { (selected, delta) ->
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                        .contentType("application/json").content("""{"status":"$selected","reason":"현장 확인"}"""))
                        .andExpect(status().isOk)
                    f.delta() shouldBe delta
                    jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 2
                    jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
                    f.assertSummaries(mvc, 100 + delta)
                    val home = if (selected in setOf("ABSENT", "EXCUSED_ABSENCE")) "NOT_OPEN" else "CHECKED_IN"
                    mvc.perform(get("/api/sessions/current-week").header("Authorization", "Bearer ${f.userToken}"))
                        .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value(home))
                }
            }
        }
        then("동종 최신 보고의 시작 경계와 실제 사건 시각 경계로 일반 감점을 구분한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                fun report(type: String, at: Instant) = jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,?,'사전 사유',?)",
                    f.generation, f.session, f.membership, type, Timestamp.from(at))
                fun correct(selected: String, time: String = "") = mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"status":"$selected"$time}""")).andExpect(status().isOk)
                report("EARLY_LEAVE", f.start.minusSeconds(10))
                correct("LATE_ONE_HOUR"); f.delta() shouldBe -10
                report("ONE_HOUR_LATE", f.start.minusSeconds(20))
                correct("LATE_THREE_HOUR"); f.delta() shouldBe -8
                report("LATE", f.start)
                correct("LATE_THREE_HOUR"); f.delta() shouldBe -14
                report("LATE", f.start.plusSeconds(30))
                correct("LATE_ONE_HOUR", ""","checkedInAt":"${f.start.plusSeconds(60)}"""")
                f.delta() shouldBe -4
                f.assertSummaries(mvc, 96)
                report("LATE", f.start.plusSeconds(60))
                correct("LATE_ONE_HOUR"); f.delta() shouldBe -10
                correct("EARLY_LEAVE_ONE_HOUR"); f.delta() shouldBe -4
                report("ABSENT", f.start.minusSeconds(48 * 3600L))
                correct("ABSENT"); f.delta() shouldBe -12
            }
        }
    }
    given("기존 규칙으로 마감된 STAFF 지각과 조퇴 복합 기록") {
        then("기존 점수는 유지하고 새 정정만 규칙 2로 전환하며 원시각과 이전 버전을 보존한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                val arrived = f.start.plusSeconds(10801)
                val departed = f.end.minusSeconds(3600)
                jdbc.update("UPDATE attendance_records SET presence_status='LATE_ONE_HOUR',staff_override_status='LATE_ONE_HOUR',checked_in_at=?,early_leave_at=?,verification_method='CODE',score_delta=-18 WHERE id=?",
                    Timestamp.from(arrived), Timestamp.from(departed), f.record)
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','최신 보고',?)",
                    f.generation, f.session, f.membership, Timestamp.from(f.start.minusSeconds(60)))
                f.assertSummaries(mvc, 82)
                f.delta() shouldBe -18
                jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 1
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"status":"LATE_ONE_HOUR"}"""))
                    .andExpect(status().isOk)
                f.delta() shouldBe -4
                f.assertSummaries(mvc, 96)
                jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_record_histories WHERE attendance_record_id=? ORDER BY id DESC LIMIT 1", Int::class.java, f.record) shouldBe 1
                jdbc.queryForObject("SELECT staff_override_status FROM attendance_record_histories WHERE attendance_record_id=? ORDER BY id DESC LIMIT 1", String::class.java, f.record) shouldBe "LATE_ONE_HOUR"
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_record_histories WHERE attendance_record_id=? ORDER BY id DESC LIMIT 1", Timestamp::class.java, f.record)!!.toInstant() shouldBe arrived
                mvc.perform(get("/api/admin/generations/${f.generation}/memberships/${f.membership}/attendance-statistics").header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.deductions.length()").value(1))
                    .andExpect(jsonPath("$.deductions[0].status").value("LATE"))
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"status":"ABSENT"}"""))
                    .andExpect(status().isOk)
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record)!!.toInstant() shouldBe arrived
                jdbc.queryForObject("SELECT early_leave_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record)!!.toInstant() shouldBe departed
                jdbc.queryForObject("SELECT verification_method FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "CODE"
                mvc.perform(get("/api/sessions/current-week").header("Authorization", "Bearer ${f.userToken}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("NOT_OPEN"))
                mvc.perform(get("/api/attendance-history").header("Authorization", "Bearer ${f.userToken}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].attendanceStatus").value("ABSENT"))
                mvc.perform(get("${f.listPath}/${f.membership}").header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.summary.rawAttendanceStatus").value("ABSENT"))
                    .andExpect(jsonPath("$.items[0].type").value("STAFF_CORRECTION"))
                    .andExpect(jsonPath("$.items[0].nextStatus").value("ABSENT"))
            }
        }
    }
    given("실패하는 STAFF 정정 요청") {
        then("상태만 정정하면 과거 시각의 충돌은 허용하되 선택한 조퇴의 새 실제 시각은 순서를 검증한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE attendance_records SET checked_in_at=?,early_leave_at=?,verification_method='CODE' WHERE id=?",
                    Timestamp.from(f.start.plusSeconds(7200)), Timestamp.from(f.start.plusSeconds(3600)), f.record)
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json")
                    .content("""{"status":"EARLY_LEAVE"}"""))
                    .andExpect(status().isOk)
                f.delta() shouldBe -14
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json")
                    .content("""{"status":"EARLY_LEAVE","checkedInAt":"${f.start.plusSeconds(10800)}"}"""))
                    .andExpect(status().isBadRequest)
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 1
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json")
                    .content("""{"status":"LATE_ONE_HOUR","checkedInAt":"${f.start.plusSeconds(14400)}"}"""))
                    .andExpect(status().isOk)
                f.delta() shouldBe -10
            }
        }
        then("잘못된 제공 시각과 공결 사유 및 마감 미출석은 거절하고 이벤트 저장 실패도 전부 롤백한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                listOf("""{"status":"PRESENT","checkedInAt":"${f.end}"}""",
                    """{"status":"EARLY_LEAVE","earlyLeaveAt":"${f.start}"}""",
                    """{"status":"EARLY_LEAVE_ONE_HOUR","checkedInAt":"${f.start.plusSeconds(60)}","earlyLeaveAt":"${f.start.plusSeconds(30)}"}""",
                    """{"status":"EXCUSED_ABSENCE"}""", """{"status":"UNDECIDED"}""").forEach { body ->
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content(body))
                        .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                }
                val constraint = "ck_manual_event_${f.staff}"
                jdbc.execute("ALTER TABLE attendance_event_log ADD CONSTRAINT $constraint CHECK (event_type <> 'STAFF_CORRECTION') NOT VALID")
                try {
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"status":"PRESENT"}"""))
                        .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                    f.delta() shouldBe -20
                    jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 1
                    jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 0
                    jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=?", Int::class.java, f.session) shouldBe 0
                } finally { jdbc.execute("ALTER TABLE attendance_event_log DROP CONSTRAINT $constraint") }
                mvc.perform(patch(f.path).contentType("application/json").content("""{"status":"PRESENT"}""")).andExpect(status().isUnauthorized)
            }
        }
    }
    given("운영진이 시각 없이 정정한 TEAM 출석") {
        then("이후 팀 사진 승인과 마감이 상태·규칙 버전·빈 원시각을 덮어쓰지 않는다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL,session_type='TEAM',location_name=NULL WHERE id=?", f.session)
                val photo = f.photo()
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"status":"PRESENT"}"""))
                    .andExpect(status().isOk)
                mvc.perform(post("/api/admin/generations/${f.generation}/sessions/${f.session}/team-attendance-photos/$photo/decision")
                    .header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"decision":"APPROVED"}"""))
                    .andExpect(status().isOk)
                mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                f.delta() shouldBe 0
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
                jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 2
                jdbc.queryForObject("SELECT applied FROM attendance_event_log WHERE session_id=? AND event_type='TEAM_PHOTO_DECISION'", Boolean::class.java, f.session) shouldBe false
                f.assertSummaries(mvc, 100)
            }
        }
        then("마감 전 UNDECIDED의 기존 reset은 원시각을 지우고 기존 앱 인증 가드 의미를 유지한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
                jdbc.update("UPDATE attendance_records SET checked_in_at=?,early_leave_at=?,verification_method='CODE' WHERE id=?", Timestamp.from(f.start), Timestamp.from(f.end.minusSeconds(60)), f.record)
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"status":"UNDECIDED"}"""))
                    .andExpect(status().isOk)
                jdbc.queryForMap("SELECT presence_status,staff_override_status FROM attendance_records WHERE id=?", f.record).values.toSet() shouldBe setOf("UNDECIDED")
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
                jdbc.queryForObject("SELECT early_leave_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
                jdbc.queryForObject("SELECT verification_method FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe null
            }
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class ManualAttendanceHttpConfiguration

private class ManualAttendanceHttpFixture(private val jdbc: JdbcTemplate, staffAuth: StaffAuthenticationService) : AutoCloseable {
    private val marker = UUID.randomUUID().toString()
    val start = Instant.now().atZone(ZoneId.of("Asia/Seoul")).toLocalDate().atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant()
    val end = start.plusSeconds(5 * 3600)
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'수동 정정 검증',CURRENT_DATE-30,CURRENT_DATE+30) RETURNING id", Long::class.java, 189000 + kotlin.math.abs(marker.hashCode() % 100000))!!
    val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('test-password',gen_salt('bf',12))) RETURNING id", Long::class.java, "manual-$marker")!!
    val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('정정 회원',?,'GOOGLE',?) RETURNING id", Long::class.java, "+8210${10000000 + kotlin.math.abs(marker.hashCode() % 80000000)}", marker)!!
    val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now()) RETURNING id", Long::class.java, user)!!
    val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER',now()-interval '2 days',now()-interval '2 days') RETURNING id", Long::class.java, user, member, generation)!!
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name,attendance_closed_at) VALUES (?,'상태 단독 정정','REGULAR',?,?,'장소',now()) RETURNING id", Long::class.java, generation, Timestamp.from(start), Timestamp.from(end))!!
    val record = jdbc.queryForObject("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,score_delta,score_calculated_at) VALUES (?,?,?,'ABSENT',-20,now()) RETURNING id", Long::class.java, generation, session, membership)!!
    val listPath = "/api/admin/generations/$generation/sessions/$session/attendance"
    val path = "$listPath/$membership"
    val token = staffAuth.login(StaffLoginCommand("manual-$marker", "test-password")).accessToken
    val userToken = "manual-user-$marker"
    init {
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
            UUID.randomUUID(), user, hash(userToken), hash("refresh-$marker"), Timestamp.from(Instant.now().plusSeconds(3600)), Timestamp.from(Instant.now().plusSeconds(7200)))
    }
    fun delta() = jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE id=?", Int::class.java, record)
    fun photo(): Long {
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'수동 팀') RETURNING id", Long::class.java, generation)!!
        jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", team, membership)
        val key = "manual-photo-$marker"
        val upload = jdbc.queryForObject("INSERT INTO team_attendance_photo_uploads(generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at) VALUES (?,?,?,?,?,'image/png',1,?,?) RETURNING id", Long::class.java,
            generation, session, team, membership, key, "a".repeat(64), Timestamp.from(end))!!
        val photo = jdbc.queryForObject("INSERT INTO team_attendance_photos(upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at) VALUES (?,?,?,?,?,?,'version','image/png',1,?,?,?) RETURNING id", Long::class.java,
            upload, generation, session, team, membership, key, "a".repeat(64), Timestamp.from(start), Timestamp.from(start))!!
        jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?, '정정 회원',TRUE)", photo, membership)
        return photo
    }
    fun assertSummaries(mvc: MockMvc, score: Int) {
        mvc.perform(get("/api/attendance-scores/me").header("Authorization", "Bearer $userToken"))
            .andExpect(status().isOk).andExpect(jsonPath("$.totalScore").value(score))
        mvc.perform(get("/api/admin/generations/$generation/attendance-statistics").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andExpect(jsonPath("$.items[0].totalScore").value(score))
        mvc.perform(get("/api/admin/generations/$generation/memberships/$membership/attendance-statistics").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andExpect(jsonPath("$.totalScore").value(score))
        mvc.perform(get("/api/admin/generations/$generation/members").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andExpect(jsonPath("$.items[0].attendanceScore").value(score))
        mvc.perform(get("/api/admin/generations/$generation/members/$member").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andExpect(jsonPath("$.attendanceScore").value(score))
    }
    override fun close() {
        jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", session)
        jdbc.update("DELETE FROM team_attendance_photo_members WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", session)
        jdbc.update("DELETE FROM team_attendance_photos WHERE session_id=?", session)
        jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_record_histories WHERE attendance_record_id=?", record)
        jdbc.update("DELETE FROM attendance_records WHERE id=?", record)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE id=?", membership)
        jdbc.update("DELETE FROM teams WHERE generation_id=?", generation)
        jdbc.update("DELETE FROM members WHERE id=?", member)
        jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
        jdbc.update("DELETE FROM users WHERE id=?", user)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
        jdbc.update("DELETE FROM staff WHERE id=?", staff)
    }
}
