package backend.yappplus.attendance

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    given("운영진이 현재 세션의 지각·조퇴를 시각 없이 복수 정정하면") {
        then("선택을 교체하고 마감 후 정정과 해제를 확정 점수에 반영한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                val now = requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)).toInstant()
                val start = now.minusSeconds(7200)
                val end = now.plusSeconds(7200)
                jdbc.update("UPDATE sessions SET starts_at=?,ends_at=?,attendance_closed_at=NULL WHERE id=?", Timestamp.from(start), Timestamp.from(end), f.session)
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','사전 보고',?)",
                    f.generation, f.session, f.membership, Timestamp.from(start.minusSeconds(60)))
                fun correct(body: String) = mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content(body))
                correct("""{"statuses":["LATE_THREE_HOUR","UNEXCUSED_EARLY_LEAVE_THREE_HOUR"]}""").andExpect(status().isOk)
                mvc.perform(get(f.listPath).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].effectiveStatus").value("LATE_AND_EARLY_LEAVE"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-22))
                val sameTimestamp = jdbc.queryForObject("""SELECT r.staff_override_at=h.changed_at AND e.occurred_at=h.changed_at
                    FROM attendance_records r JOIN attendance_record_histories h ON h.attendance_record_id=r.id
                    JOIN attendance_event_log e ON e.attendance_history_id=h.id WHERE r.id=?""", Boolean::class.java, f.record)
                sameTimestamp shouldBe true
                correct("""{"statuses":["LATE_THREE_HOUR"]}""").andExpect(status().isOk)
                mvc.perform(get(f.path).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.summary.effectiveStatus").value("LATE"))
                    .andExpect(jsonPath("$.items[0].previousSelectedStatuses.length()").value(2))
                    .andExpect(jsonPath("$.items[0].nextSelectedStatuses[0]").value("LATE_THREE_HOUR"))
                mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}")).andExpect(status().isOk)
                f.delta() shouldBe -8
                f.assertSummaries(mvc, 92)
                val closedAt = jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?", Timestamp::class.java, f.session)
                correct("""{"statuses":["PRESENT"]}""").andExpect(status().isOk)
                f.delta() shouldBe 0
                f.assertSummaries(mvc, 100)
                jdbc.queryForObject("SELECT next_score_delta FROM attendance_record_histories WHERE attendance_record_id=? ORDER BY id DESC LIMIT 1", Int::class.java, f.record) shouldBe 0
                correct("""{"statuses":[]}""").andExpect(status().isOk)
                f.delta() shouldBe -20
                f.assertSummaries(mvc, 80)
                mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}")).andExpect(status().isOk)
                f.delta() shouldBe -20
                jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?", Timestamp::class.java, f.session) shouldBe closedAt
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 4
            }
        }
    }
    given("유효한 결석 보고가 있더라도") {
        then("운영진이 선택한 무단 결석은 고정 -20점을 반영한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                val now = requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)).toInstant()
                val start = now.minusSeconds(4 * 3600)
                jdbc.update("UPDATE sessions SET starts_at=?,ends_at=?,attendance_closed_at=NULL WHERE id=?",
                    Timestamp.from(start), Timestamp.from(now.plusSeconds(3600)), f.session)
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'ABSENT','사전 보고',?)",
                    f.generation, f.session, f.membership, Timestamp.from(start.minusSeconds(48 * 3600)))
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"statuses":["UNEXCUSED_ABSENT"]}"""))
                    .andExpect(status().isOk)
                mvc.perform(get(f.listPath).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].effectiveStatus").value("ABSENT"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-20))
                mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}")).andExpect(status().isOk)
                f.delta() shouldBe -20
                mvc.perform(get("/api/admin/generations/${f.generation}/memberships/${f.membership}/attendance-statistics")
                    .header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.deductions.length()").value(1))
                    .andExpect(jsonPath("$.deductions[0].status").value("ABSENT"))
            }
        }
    }
    given("출석 마감과 운영진 정정이 동시에 들어오면") {
        then("세션 잠금 순서대로 한 번 확정하며 마감 뒤 저장은 불가능하다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
                val ready = CountDownLatch(2)
                val fire = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val patch = executor.submit<Int> {
                        ready.countDown()
                        check(fire.await(5, TimeUnit.SECONDS))
                        mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                            .contentType("application/json").content("""{"statuses":["PRESENT"]}"""))
                            .andReturn().response.status
                    }
                    val close = executor.submit<Int> {
                        ready.countDown()
                        check(fire.await(5, TimeUnit.SECONDS))
                        mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}"))
                            .andReturn().response.status
                    }
                    check(ready.await(5, TimeUnit.SECONDS))
                    fire.countDown()
                    close.get(10, TimeUnit.SECONDS) shouldBe 200
                    patch.get(10, TimeUnit.SECONDS) shouldBe 200
                    f.delta() shouldBe 0
                    jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 1
                } finally {
                    executor.shutdownNow()
                }
            }
        }
    }
    given("출석 마감 뒤에 가입한 PLAYER의 출결 행이 없으면") {
        then("명단에서 미등록으로 조회하고 첫 저장부터 해당 세션만 확정 점수에 포함한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("DELETE FROM attendance_records WHERE id=?", f.record)
                jdbc.update("""UPDATE memberships SET joined_at=statement_timestamp(), status_changed_at=statement_timestamp()
                    WHERE id=?""", f.membership)
                val joinedAt = jdbc.queryForObject("SELECT joined_at FROM memberships WHERE id=?", Timestamp::class.java, f.membership)
                val auth = "Bearer ${f.token}"
                fun save(statuses: String) = mvc.perform(patch(f.path).header("Authorization", auth)
                    .contentType("application/json").content("""{"statuses":$statuses}"""))

                mvc.perform(get(f.listPath).header("Authorization", auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].attendanceRegistered").value(false))
                    .andExpect(jsonPath("$.items[0].status").value("UNDECIDED"))
                f.assertSummaries(mvc, 100)
                save("[]").andExpect(status().isConflict)
                save("""["ABSENT"]""").andExpect(status().isOk)
                mvc.perform(get(f.listPath).header("Authorization", auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].attendanceRegistered").value(true))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-12))
                f.assertSummaries(mvc, 88)
                save("[]").andExpect(status().isConflict)
                save("""["PRESENT"]""").andExpect(status().isOk)
                f.assertSummaries(mvc, 100)
                jdbc.queryForObject("SELECT joined_at FROM memberships WHERE id=?", Timestamp::class.java, f.membership) shouldBe joinedAt
                jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE session_id=? AND membership_id=? AND retroactively_registered", Int::class.java, f.session, f.membership) shouldBe 1
                jdbc.queryForObject("""SELECT count(*) FROM attendance_record_histories h JOIN attendance_records a
                    ON h.attendance_record_id=a.id WHERE a.session_id=? AND a.membership_id=?""",
                    Int::class.java, f.session, f.membership) shouldBe 2
            }
        }
    }
    given("마감 후 가입한 PLAYER에게 확정 점수가 없는 미정 출결 행이 있으면") {
        then("빈 선택을 거절하고 수동 결석 선택은 기존 행에 확정 점수와 이력을 저장한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("""UPDATE memberships SET joined_at=statement_timestamp(), status_changed_at=statement_timestamp()
                    WHERE id=?""", f.membership)
                val joinedAt = jdbc.queryForObject("SELECT joined_at FROM memberships WHERE id=?", Timestamp::class.java, f.membership)
                jdbc.update("""UPDATE attendance_records
                    SET presence_status='UNDECIDED', score_delta=NULL, close_generated_at=NULL WHERE id=?""", f.record)
                fun save(statuses: String) = mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"statuses":$statuses}"""))

                f.assertSummaries(mvc, 100)
                save("[]").andExpect(status().isConflict)
                save("""["ABSENT"]""").andExpect(status().isOk)
                f.delta() shouldBe -12
                f.assertSummaries(mvc, 88)
                jdbc.queryForObject("SELECT retroactively_registered FROM attendance_records WHERE id=?", Boolean::class.java, f.record) shouldBe true
                jdbc.queryForObject("SELECT joined_at FROM memberships WHERE id=?", Timestamp::class.java, f.membership) shouldBe joinedAt
                jdbc.queryForObject("SELECT next_score_delta FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe -12
                save("[]").andExpect(status().isConflict)
            }
        }
    }
    given("마감 후 출결 정정에서 확정 점수 저장이 실패하면") {
        then("출결 상태와 확정 점수 및 정정 이력을 롤백한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.execute("ALTER TABLE attendance_records ADD CONSTRAINT test_reject_corrected_score CHECK (id <> ${f.record} OR score_delta <> 0)")
                try {
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                        .contentType("application/json").content("""{"statuses":["PRESENT"]}"""))
                        .andExpect(status().isServiceUnavailable)
                    f.delta() shouldBe -20
                    jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "ABSENT"
                    jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 0
                    jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 0
                } finally {
                    jdbc.execute("ALTER TABLE attendance_records DROP CONSTRAINT test_reject_corrected_score")
                }
            }
        }
    }
    given("기존 규칙으로 마감된 STAFF 지각 기록") {
        then("정정 전에는 이전 점수를 사용하고 마감 후 첫 정정에 새 점수를 적용한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE attendance_records SET presence_status='LATE_ONE_HOUR',staff_override_status='LATE_ONE_HOUR',staff_override_policy_version=2,score_delta=-10 WHERE id=?", f.record)
                f.assertSummaries(mvc, 90)
                listOf("PRESENT", "ABSENT", "UNEXCUSED_ABSENT", "LATE_ONE_HOUR", "EARLY_LEAVE_ONE_HOUR").forEach { selected ->
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                        .contentType("application/json").content("""{"statuses":["$selected"]}"""))
                        .andExpect(status().isOk)
                }
                f.delta() shouldBe -4
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 5
            }
        }
    }
    given("과거 규칙의 수동 정정을 해제하면") {
        then("마감 당시 자동 결석을 다시 살리지 않고 현재 자동 인증 기록만 복원한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
                fun historical(status: String) = jdbc.update(
                    """INSERT INTO attendance_record_histories(attendance_record_id,generation_id,presence_status,change_reason,changed_by_staff_id,changed_at)
                       VALUES (?,?,?,'이전 정정',?,clock_timestamp())""", f.record, f.generation, status, f.staff,
                )
                fun clear() = mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content("""{"statuses":[]}""")).andExpect(status().isOk)
                historical("ABSENT")
                jdbc.update("""UPDATE attendance_records SET presence_status='UNDECIDED',
                    staff_override_status='PRESENT',staff_override_policy_version=2 WHERE id=?""", f.record)
                clear()
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "UNDECIDED"
                val checkedInAt = Timestamp.from(f.start.plusSeconds(60))
                jdbc.update("""UPDATE attendance_records SET presence_status='LATE_ONE_HOUR',
                    staff_override_status='UNDECIDED',staff_override_policy_version=2,
                    verification_method='CODE',checked_in_at=?,early_leave_at=? WHERE id=?""",
                    checkedInAt, Timestamp.from(f.end.minusSeconds(3600)), f.record)
                clear()
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "LATE_ONE_HOUR"
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe checkedInAt
                jdbc.queryForObject("SELECT early_leave_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
            }
        }
    }
    given("실패하는 STAFF 정정 요청") {
        then("잘못된 조합·시각·사유를 거절하고 이벤트 저장 실패는 전부 롤백한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
                listOf("""{"statuses":["PRESENT"],"checkedInAt":"${f.end}"}""",
                    """{"statuses":["LATE","ABSENT"]}""",
                    """{"statuses":["LATE_ONE_HOUR","UNEXCUSED_LATE_ONE_HOUR"]}""",
                    """{"statuses":["ABSENT","PRESENT"]}""", """{"statuses":["PRESENT","PRESENT"]}""",
                    """{"statuses":[0]}""", """{"status":0}""", """{"statuses":[null]}""",
                    """{"statuses":["PRESENT"],"status":null}""", """{"statuses":null,"status":"PRESENT"}""").forEach { body ->
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content(body))
                        .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                }
                val constraint = "ck_manual_event_${f.staff}"
                jdbc.execute("ALTER TABLE attendance_event_log ADD CONSTRAINT $constraint CHECK (event_type <> 'STAFF_CORRECTION') NOT VALID")
                try {
                    mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"statuses":["PRESENT"]}"""))
                        .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                    f.delta() shouldBe -20
                    jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 1
                    jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id=?", Int::class.java, f.record) shouldBe 0
                    jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=?", Int::class.java, f.session) shouldBe 0
                } finally { jdbc.execute("ALTER TABLE attendance_event_log DROP CONSTRAINT $constraint") }
                mvc.perform(patch(f.path).contentType("application/json").content("""{"statuses":["PRESENT"]}""")).andExpect(status().isUnauthorized)
            }
        }
    }
    given("운영진이 시각 없이 정정한 TEAM 출석") {
        then("이후 팀 사진 승인과 마감이 상태·규칙 버전·빈 원시각을 덮어쓰지 않는다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL,session_type='TEAM',location_name=NULL,starts_at=starts_at-interval '1 day',ends_at=ends_at-interval '1 day' WHERE id=?", f.session)
                val photo = f.photo()
                mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"statuses":["PRESENT"]}"""))
                    .andExpect(status().isOk)
                mvc.perform(post("/api/admin/generations/${f.generation}/sessions/${f.session}/team-attendance-photos/$photo/decision")
                    .header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"decision":"APPROVED"}"""))
                    .andExpect(status().isOk)
                jdbc.update("UPDATE sessions SET ends_at=? WHERE id=?", Timestamp.from(f.start.minusSeconds(86400).plusSeconds(3600)), f.session)
                mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                f.delta() shouldBe 0
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe null
                jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, f.record) shouldBe 3
                jdbc.queryForObject("SELECT applied FROM attendance_event_log WHERE session_id=? AND event_type='TEAM_PHOTO_DECISION'", Boolean::class.java, f.session) shouldBe false
                f.assertSummaries(mvc, 100)
            }
        }
        then("수동 마감은 세션 종료와 사진 심사를 기다리고 승인 이후에만 점수를 확정한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL,session_type='TEAM',location_name=NULL,starts_at=starts_at-interval '1 day',ends_at=ends_at-interval '1 day' WHERE id=?", f.session)
                val photo = f.photo()
                val submittedAt = Timestamp.from(f.start.minusSeconds(86400).plusSeconds(1800))
                jdbc.update("UPDATE team_attendance_photos SET submitted_at=? WHERE id=?", submittedAt, photo)
                fun close() = mvc.perform(post("${f.listPath}/close").header("Authorization", "Bearer ${f.token}"))
                jdbc.update("UPDATE sessions SET ends_at=clock_timestamp()+interval '1 hour' WHERE id=?", f.session)
                close().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("TEAM_ATTENDANCE_CLOSE_TOO_EARLY"))
                jdbc.update("UPDATE sessions SET ends_at=clock_timestamp()-interval '1 millisecond' WHERE id=?", f.session)
                close().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("TEAM_ATTENDANCE_PENDING"))
                jdbc.queryForObject("SELECT status FROM team_attendance_photos WHERE id=?", String::class.java, photo) shouldBe "PENDING"
                mvc.perform(post("/api/admin/generations/${f.generation}/sessions/${f.session}/team-attendance-photos/$photo/decision")
                    .header("Authorization", "Bearer ${f.token}").contentType("application/json").content("""{"decision":"APPROVED"}"""))
                    .andExpect(status().isOk)
                close().andExpect(status().isOk)
                f.delta() shouldBe 0
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe submittedAt
                f.assertSummaries(mvc, 100)
                mvc.perform(get(f.path).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].automaticPhotoDecision").value(false))
                    .andExpect(jsonPath("$.items[0].actorStaffId").isNumber)
            }
        }
        then("빈 선택은 자동 출석 상태와 원래 체크인·조퇴 시각을 복원한다") {
            ManualAttendanceHttpFixture(jdbc, staffAuth).use { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
                val original = Timestamp.from(f.start.plusSeconds(60))
                val depart = Timestamp.from(f.end.minusSeconds(60))
                jdbc.update("""UPDATE attendance_records SET presence_status='LATE_ONE_HOUR',
                    checked_in_at=?,early_leave_at=?,verification_method='CODE' WHERE id=?""", original, depart, f.record)
                fun correct(body: String) = mvc.perform(patch(f.path).header("Authorization", "Bearer ${f.token}")
                    .contentType("application/json").content(body)).andExpect(status().isOk)
                correct("""{"statuses":["PRESENT"]}""")
                correct("""{"statuses":[]}""")
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "LATE_ONE_HOUR"
                jdbc.queryForObject("SELECT staff_override_status FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe null
                jdbc.queryForObject("SELECT checked_in_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe original
                jdbc.queryForObject("SELECT early_leave_at FROM attendance_records WHERE id=?", Timestamp::class.java, f.record) shouldBe depart
                jdbc.queryForObject("SELECT verification_method FROM attendance_records WHERE id=?", String::class.java, f.record) shouldBe "CODE"
                mvc.perform(get(f.listPath).header("Authorization", "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].effectiveStatus").value("LATE_AND_EARLY_LEAVE"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-20))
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
    val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, "manual-$marker")!!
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
        jdbc.update("DELETE FROM attendance_record_histories WHERE attendance_record_id IN (SELECT id FROM attendance_records WHERE session_id=?)", session)
        jdbc.update("DELETE FROM attendance_records WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        val approvalJobs = "SELECT id FROM notification_jobs WHERE session_id=? AND source='TEAM_PHOTO_APPROVAL'"
        jdbc.update("DELETE FROM notification_recipients WHERE job_id IN ($approvalJobs)", session)
        jdbc.update("DELETE FROM notification_status_history WHERE job_id IN ($approvalJobs)", session)
        jdbc.update("DELETE FROM notification_jobs WHERE session_id=? AND source='TEAM_PHOTO_APPROVAL'", session)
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
