package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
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
internal class AdminAttendanceDetailAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("운영진이 현재 기수의 한 회원 출결 상세를 열면") {
        then("현재 원상태·보고 이력·수동 정정·멱등 명찰·커서를 같은 Staff 권한으로 조회한다") {
            val fixture = AttendanceDetailHttpFixture(jdbc, staffAuth)
            try {
                val path = fixture.path
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer invalid-app-token"))
                    .andExpect(status().isUnauthorized)
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, fixture.auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.summary.rawAttendanceStatus").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.summary.badgeDistributed").value(false))
                    .andExpect(jsonPath("$.items.length()").value(0))

                mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, fixture.auth)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["PRESENT"],"reason":"현장 확인"}"""))
                    .andDo { result -> println("DEBUG attendance detail patch: ${result.response.status} ${result.response.contentAsString}") }
                    .andExpect(status().isOk)
                val badge = "$path/badge"
                repeat(2) {
                    mvc.perform(patch(badge).header(HttpHeaders.AUTHORIZATION, fixture.auth)
                        .contentType(MediaType.APPLICATION_JSON).content("""{"enabled":true}"""))
                        .andExpect(status().isOk)
                }
                mvc.perform(patch(badge).header(HttpHeaders.AUTHORIZATION, fixture.auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"enabled":false}"""))
                    .andExpect(status().isOk)
                repeat(21) { index -> fixture.report("보고${index + 1}") }

                val first = JsonMapper.builder().build().readTree(mvc.perform(get(path)
                    .header(HttpHeaders.AUTHORIZATION, fixture.auth)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.summary.rawAttendanceStatus").value("PRESENT"))
                    .andExpect(jsonPath("$.summary.latestReport.reason").value("보고21"))
                    .andExpect(jsonPath("$.summary.badgeDistributed").value(false))
                    .andExpect(jsonPath("$.items.length()").value(20))
                    .andReturn().response.contentAsString)
                val cursor = first.path("nextCursor").asText()
                cursor.isNotEmpty() shouldBe true
                val second = JsonMapper.builder().build().readTree(mvc.perform(get(path).param("cursor", cursor)
                    .header(HttpHeaders.AUTHORIZATION, fixture.auth)).andExpect(status().isOk)
                    .andReturn().response.contentAsString)
                second.path("items").size() shouldBe 4
                second.path("nextCursor").isNull shouldBe true
                second.path("items").map { it.path("type").asText() }.toSet() shouldBe
                    setOf("STAFF_CORRECTION", "BADGE_DISTRIBUTED", "BADGE_CANCELLED", "REPORT_SUBMITTED")

                mvc.perform(get(path).param("cursor", "broken!").header(HttpHeaders.AUTHORIZATION, fixture.auth))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_DETAIL_CURSOR"))
                mvc.perform(get(path.replace("/${fixture.membership}", "/not-a-number"))
                    .header(HttpHeaders.AUTHORIZATION, fixture.auth)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                mvc.perform(get(path.replace("/generations/${fixture.generation}/", "/generations/999999999/"))
                    .header(HttpHeaders.AUTHORIZATION, fixture.auth)).andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_DETAIL_NOT_FOUND"))
                jdbc.update("UPDATE memberships SET status='WITHDRAWN',status_changed_at=clock_timestamp(),withdrawn_at=clock_timestamp() WHERE id=?", fixture.membership)
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, fixture.auth)).andExpect(status().isNotFound)
            } finally { fixture.close() }
        }
    }
    given("이력 저장이 실패하는 출결 정정 요청이면") {
        then("503을 반환하고 원 출결과 정정 이력을 함께 롤백한다") {
            val fixture = AttendanceDetailHttpFixture(jdbc, staffAuth)
            try {
                jdbc.execute("CREATE FUNCTION reject_detail_event_test() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RAISE EXCEPTION ''event rejected''; END'")
                jdbc.execute("CREATE TRIGGER reject_detail_event_test BEFORE INSERT ON attendance_event_log FOR EACH ROW EXECUTE FUNCTION reject_detail_event_test()")
                mvc.perform(patch(fixture.path).header(HttpHeaders.AUTHORIZATION, fixture.auth)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["PRESENT"],"reason":"현장 확인"}"""))
                    .andExpect(status().isServiceUnavailable)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE attendance_record_id IN (SELECT id FROM attendance_records WHERE membership_id=?)",
                    Long::class.java, fixture.membership) shouldBe 0L
                jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE membership_id=?", Long::class.java,
                    fixture.membership) shouldBe 0L
                jdbc.execute("DROP TRIGGER reject_detail_event_test ON attendance_event_log")
                mvc.perform(patch(fixture.path).header(HttpHeaders.AUTHORIZATION, fixture.auth)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["PRESENT"],"reason":"현장 확인"}"""))
                    .andExpect(status().isOk)
                jdbc.execute("CREATE TRIGGER reject_detail_event_test BEFORE INSERT ON attendance_event_log FOR EACH ROW EXECUTE FUNCTION reject_detail_event_test()")
                mvc.perform(patch("${fixture.path}/badge").header(HttpHeaders.AUTHORIZATION, fixture.auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"enabled":true}"""))
                    .andExpect(status().isServiceUnavailable)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                jdbc.queryForObject("SELECT badge_verified_at FROM attendance_records WHERE membership_id=?",
                    Timestamp::class.java, fixture.membership) shouldBe null
            } finally {
                jdbc.execute("DROP TRIGGER IF EXISTS reject_detail_event_test ON attendance_event_log")
                jdbc.execute("DROP FUNCTION IF EXISTS reject_detail_event_test()")
                fixture.close()
            }
        }
    }
})

private class AttendanceDetailHttpFixture(private val jdbc: JdbcTemplate, staffAuth: StaffAuthenticationService) : AutoCloseable {
    private val marker = UUID.randomUUID().toString()
    private val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('test-password',gen_salt('bf',12))) RETURNING id",
        Long::class.java, "detail-$marker")!!
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (83156,'상세 조회',CURRENT_DATE - 5,CURRENT_DATE + 5) RETURNING id",
        Long::class.java)!!
    private val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('상세 회원',?,'APPLE',?) RETURNING id",
        Long::class.java, "+8210${marker.filter(Char::isDigit).padEnd(8, '0').take(8)}", marker)!!
    private val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,now()) RETURNING id",
        Long::class.java, user, staff)!!
    val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER','PM',CURRENT_DATE,CURRENT_TIMESTAMP) RETURNING id",
        Long::class.java, user, member, generation)!!
    val start: Instant = Instant.now().minusSeconds(3600)
    private val end = start.plusSeconds(7200)
    private val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'상세 세션','REGULAR',?,?,'장소') RETURNING id",
        Long::class.java, generation, Timestamp.from(start), Timestamp.from(end))!!
    val path = "/api/admin/generations/$generation/sessions/$session/attendance/$membership"
    val auth = "Bearer ${staffAuth.login(StaffLoginCommand("detail-$marker", "test-password")).accessToken}"

    fun report(reason: String) {
        val id = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE',?,clock_timestamp()) RETURNING id",
            Long::class.java, generation, session, membership, reason)!!
        jdbc.update("INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,report_submission_id) SELECT generation_id,session_id,membership_id,'REPORT_SUBMITTED',submitted_at,id FROM attendance_report_submissions WHERE id=?", id)
    }

    override fun close() {
        jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_record_histories WHERE attendance_record_id IN (SELECT id FROM attendance_records WHERE session_id=?)", session)
        jdbc.update("DELETE FROM attendance_records WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE id=?", membership)
        jdbc.update("DELETE FROM members WHERE id=?", member)
        jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
        jdbc.update("DELETE FROM users WHERE id=?", user)
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
        jdbc.update("DELETE FROM staff WHERE id=?", staff)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
}
