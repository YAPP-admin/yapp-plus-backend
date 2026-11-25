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
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import com.fasterxml.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, EarlyLeaveHttpClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminEarlyLeaveBucketAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("운영진이 실제 조퇴 시간과 다른 감점 구간을 선택하면") {
        listOf("EARLY_LEAVE_ONE_HOUR" to -10, "EARLY_LEAVE_THREE_HOUR" to -14).forEach { (bucket, delta) ->
            then("$bucket 선택값과 예상 감점을 HTTP 출석 목록에 그대로 반환한다") {
                val fixture = EarlyLeaveHttpFixture(jdbc, staffAuth)
                try {
                    mvc.perform(patch("${fixture.path}/${fixture.membership}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${fixture.token}")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"status":"$bucket","checkedInAt":"${fixture.start}","earlyLeaveAt":"${fixture.end.minusSeconds(60)}"}"""))
                        .andExpect(status().isOk)
                    mvc.perform(get(fixture.path).header(HttpHeaders.AUTHORIZATION, "Bearer ${fixture.token}"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.items[0].status").value(bucket))
                        .andExpect(jsonPath("$.items[0].scoreDelta").value(delta))
                } finally { fixture.close() }
            }
        }
    }
    given("조퇴 구간을 정정하고 마감하는 공개 HTTP 흐름") {
        then("실제 시각을 유지하고 확정 점수와 조퇴 사건을 사용자·운영진 조회에 함께 반영한다") {
            val fixture = EarlyLeaveHttpFixture(jdbc, staffAuth)
            try {
                val auth = "Bearer ${fixture.token}"
                val left = fixture.end.minusSeconds(10801)
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'EARLY_LEAVE','사전 보고',?)",
                    fixture.generation, fixture.session, fixture.membership, Timestamp.from(fixture.start.minusSeconds(60)))
                mvc.perform(patch("${fixture.path}/${fixture.membership}").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"status":"EARLY_LEAVE_ONE_HOUR","checkedInAt":"${fixture.start.plusSeconds(60)}","earlyLeaveAt":"$left"}"""))
                    .andExpect(status().isOk)
                mvc.perform(get(fixture.path).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].scoreDelta").value(-14))
                    .andExpect(jsonPath("$.items[0].earlyLeaveAt").value(left.toString()))
                mvc.perform(post("${fixture.path}/close").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk)
                fun assertSummaries(score: Int, earlyDelta: Int) {
                    mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${fixture.userToken}"))
                        .andExpect(status().isOk).andExpect(jsonPath("$.totalScore").value(score))
                        .andExpect(jsonPath("$.attendanceCount").value(1)).andExpect(jsonPath("$.lateCount").value(1))
                        .andExpect(jsonPath("$.earlyLeaveCount").value(1)).andExpect(jsonPath("$.absentCount").value(0))
                    mvc.perform(get("/api/attendance-history").header(HttpHeaders.AUTHORIZATION, "Bearer ${fixture.userToken}"))
                        .andExpect(status().isOk).andExpect(jsonPath("$.items[0].attendanceStatus").value("EARLY_LEAVE"))
                    mvc.perform(get("/api/admin/generations/${fixture.generation}/attendance-statistics").header(HttpHeaders.AUTHORIZATION, auth))
                        .andExpect(status().isOk).andExpect(jsonPath("$.items[0].totalScore").value(score))
                        .andExpect(jsonPath("$.items[0].lateCount").value(1)).andExpect(jsonPath("$.items[0].earlyLeaveCount").value(1))
                    mvc.perform(get("/api/admin/generations/${fixture.generation}/memberships/${fixture.membership}/attendance-statistics").header(HttpHeaders.AUTHORIZATION, auth))
                        .andExpect(status().isOk).andExpect(jsonPath("$.deductions.length()").value(2))
                        .andExpect(jsonPath("$.deductions[0].status").value("LATE"))
                        .andExpect(jsonPath("$.deductions[0].delta").value(-10))
                        .andExpect(jsonPath("$.deductions[1].status").value("EARLY_LEAVE"))
                        .andExpect(jsonPath("$.deductions[1].delta").value(earlyDelta))
                }
                assertSummaries(86, -4)
                mvc.perform(patch("${fixture.path}/${fixture.membership}").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"status":"EARLY_LEAVE_THREE_HOUR"}"""))
                    .andExpect(status().isOk)
                mvc.perform(get(fixture.path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].status").value("EARLY_LEAVE_THREE_HOUR"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-18))
                    .andExpect(jsonPath("$.items[0].checkedInAt").value(fixture.start.plusSeconds(60).toString()))
                    .andExpect(jsonPath("$.items[0].earlyLeaveAt").value(left.toString()))
                assertSummaries(82, -8)
                jdbc.queryForObject("SELECT presence_status FROM attendance_record_histories ORDER BY id DESC LIMIT 1", String::class.java) shouldBe "EARLY_LEAVE_ONE_HOUR"
                mvc.perform(patch("${fixture.path}/${fixture.membership}").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"status":"PRESENT"}"""))
                    .andExpect(status().isOk)
                jdbc.queryForObject("SELECT presence_status FROM attendance_record_histories ORDER BY id DESC LIMIT 1", String::class.java) shouldBe "EARLY_LEAVE_THREE_HOUR"
                mvc.perform(get(fixture.path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(0))
            } finally { fixture.close() }
        }
        then("시각 누락·역전과 다른 기수·소속 요청은 상태 및 감사 이력을 부분 저장하지 않는다") {
            val fixture = EarlyLeaveHttpFixture(jdbc, staffAuth)
            try {
                val path = "${fixture.path}/${fixture.membership}"
                val auth = "Bearer ${fixture.token}"
                mvc.perform(patch(path).contentType(MediaType.APPLICATION_JSON).content("""{"status":"EARLY_LEAVE_ONE_HOUR"}"""))
                    .andExpect(status().isUnauthorized)
                listOf(
                    """{"status":"EARLY_LEAVE_ONE_HOUR"}""",
                    """{"status":"EARLY_LEAVE_THREE_HOUR","checkedInAt":"${fixture.start}"}""",
                    """{"status":"EARLY_LEAVE_ONE_HOUR","checkedInAt":"${fixture.start.plusSeconds(120)}","earlyLeaveAt":"${fixture.start.plusSeconds(60)}"}""",
                ).forEach { body ->
                    mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                }
                mvc.perform(patch("/api/admin/generations/9223372036854775807/sessions/${fixture.session}/attendance/${fixture.membership}")
                    .header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content("""{"status":"EARLY_LEAVE_ONE_HOUR"}"""))
                    .andExpect(status().isNotFound)
                mvc.perform(patch("${fixture.path}/9223372036854775807").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"status":"EARLY_LEAVE_THREE_HOUR"}"""))
                    .andExpect(status().isBadRequest)
                jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE session_id=?", Long::class.java, fixture.session) shouldBe 0L
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE generation_id=?", Long::class.java, fixture.generation) shouldBe 0L
            } finally { fixture.close() }
        }
        then("TEAM 사진을 승인해도 운영진 명시 조퇴 정정이 보존된다") {
            val fixture = EarlyLeaveHttpFixture(jdbc, staffAuth, "TEAM")
            try {
                val photo = fixture.pendingPhoto()
                val auth = "Bearer ${fixture.token}"
                mvc.perform(patch("${fixture.path}/${fixture.membership}").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"status":"EARLY_LEAVE_THREE_HOUR","checkedInAt":"${fixture.start}","earlyLeaveAt":"${fixture.end.minusSeconds(60)}"}"""))
                    .andExpect(status().isOk)
                mvc.perform(post("/api/admin/generations/${fixture.generation}/sessions/${fixture.session}/team-attendance-photos/$photo/decision")
                    .header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content("""{"decision":"APPROVED"}"""))
                    .andExpect(status().isOk)
                mvc.perform(get(fixture.path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].status").value("EARLY_LEAVE_THREE_HOUR"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-14))
            } finally { fixture.close() }
        }
    }

    given("실제 OpenAPI의 어드민 출결 정정 및 조회 스키마") {
        then("기존 조퇴와 명시 구간 두 값을 같은 원본 enum에 포함한다") {
            val doc = JsonMapper.builder().build().readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
            var schema = doc.path("components").path("schemas").path("OverrideAttendanceRequest").path("properties").path("status")
            if (schema.has("\$ref")) schema = doc.at(schema.path("\$ref").asText().removePrefix("#"))
            val enumValues: Set<String> = schema.path("enum").map { it.asText() }.toSet()
            enumValues shouldBe setOf("UNDECIDED", "PRESENT", "LATE_ONE_HOUR", "LATE_THREE_HOUR", "EARLY_LEAVE",
                "EARLY_LEAVE_ONE_HOUR", "EARLY_LEAVE_THREE_HOUR", "ABSENT", "EXCUSED_ABSENCE")
            var responseStatus = doc.path("components").path("schemas").path("AdminAttendanceRow").path("properties").path("status")
            if (responseStatus.has("\$ref")) responseStatus = doc.at(responseStatus.path("\$ref").asText().removePrefix("#"))
            responseStatus.path("enum").map { it.asText() }.toSet() shouldBe enumValues
        }
    }
})

private class EarlyLeaveHttpFixture(private val jdbc: JdbcTemplate, staffAuth: StaffAuthenticationService, type: String = "REGULAR") : AutoCloseable {
    private val marker = UUID.randomUUID().toString()
    private val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('test-password',gen_salt('bf',12))) RETURNING id", Long::class.java, "early-$marker")!!
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (84001,'조퇴 구간',CURRENT_DATE - 10,CURRENT_DATE + 10) RETURNING id", Long::class.java)!!
    private val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('조퇴회원',?,'APPLE',?) RETURNING id", Long::class.java, "+8210${marker.filter(Char::isDigit).padEnd(8, '0').take(8)}", marker)!!
    private val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,now()) RETURNING id", Long::class.java, user, staff)!!
    val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER','PM','2020-01-01','2020-01-01') RETURNING id", Long::class.java, user, member, generation)!!
    val start: Instant = Instant.now().minusSeconds(4 * 3600).truncatedTo(ChronoUnit.SECONDS)
    val end = start.plusSeconds(5 * 3600)
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'조퇴 구간 세션',?,?,?,?) RETURNING id", Long::class.java, generation, type, Timestamp.from(start), Timestamp.from(end), "장소".takeIf { type == "REGULAR" })!!
    val path = "/api/admin/generations/$generation/sessions/$session/attendance"
    val token = staffAuth.login(StaffLoginCommand("early-$marker", "test-password")).accessToken
    val userToken = "early-user-$marker"
    init {
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
            UUID.randomUUID(), user, hash(userToken), hash("refresh-$marker"), Timestamp.from(end.plusSeconds(7200)), Timestamp.from(end.plusSeconds(86400)))
    }
    fun pendingPhoto(): Long {
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'조퇴팀') RETURNING id", Long::class.java, generation)!!
        jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", team, membership)
        val key = "early-photo-$marker"
        val upload = jdbc.queryForObject("""INSERT INTO team_attendance_photo_uploads(generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at,submitted_at)
            VALUES (?,?,?,?,?,'image/png',1,?,?,?) RETURNING id""", Long::class.java, generation, session, team, membership, key, "a".repeat(64), Timestamp.from(end), Timestamp.from(start))!!
        val photo = jdbc.queryForObject("""INSERT INTO team_attendance_photos(upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at)
            VALUES (?,?,?,?,?,?,'test-version','image/png',1,?,?,?) RETURNING id""", Long::class.java, upload, generation, session, team, membership, key, "a".repeat(64), Timestamp.from(start), Timestamp.from(start))!!
        jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?,'조퇴회원',TRUE)", photo, membership)
        return photo
    }
    override fun close() {
        jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", session)
        jdbc.update("DELETE FROM team_attendance_photo_members WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", session)
        jdbc.update("DELETE FROM team_attendance_photos WHERE session_id=?", session)
        jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_record_histories WHERE attendance_record_id IN (SELECT id FROM attendance_records WHERE session_id=?)", session)
        jdbc.update("DELETE FROM attendance_records WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE id=?", membership)
        jdbc.update("DELETE FROM teams WHERE generation_id=?", generation)
        jdbc.update("DELETE FROM members WHERE id=?", member)
        jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
        jdbc.update("DELETE FROM users WHERE id=?", user)
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
        jdbc.update("DELETE FROM staff WHERE id=?", staff)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
}

@TestConfiguration(proxyBeanMethods = false)
// 별도 Spring context와 DB로 다른 인수 테스트의 활성 기수 데이터와 격리한다.
internal class EarlyLeaveHttpClockConfiguration
