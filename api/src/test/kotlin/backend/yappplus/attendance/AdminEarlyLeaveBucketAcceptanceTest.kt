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
    given("기존 명시 조퇴 구간과 새 정정 계약을 함께 사용하면") {
        then("기존 마감 점수는 계속 조회되고 시간 구간을 직접 지정하는 새 요청은 거절된다") {
            EarlyLeaveHttpFixture(jdbc, staffAuth).use { f ->
                val auth = "Bearer ${f.token}"
                jdbc.update("""INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,
                    staff_override_status,staff_override_policy_version,score_delta,score_calculated_at)
                    VALUES (?,?,?,'EARLY_LEAVE_THREE_HOUR','EARLY_LEAVE_THREE_HOUR',2,-14,now())""",
                    f.generation, f.session, f.membership)
                jdbc.update("UPDATE sessions SET attendance_closed_at=now() WHERE id=?", f.session)
                mvc.perform(get(f.path).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].status").value("EARLY_LEAVE_THREE_HOUR"))
                    .andExpect(jsonPath("$.items[0].scoreDelta").value(-14))
                mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.userToken}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.totalScore").value(86))
                listOf("LATE_ONE_HOUR", "LATE_THREE_HOUR", "EARLY_LEAVE_ONE_HOUR", "EARLY_LEAVE_THREE_HOUR").forEach { value ->
                    mvc.perform(patch("${f.path}/${f.membership}").header(HttpHeaders.AUTHORIZATION, auth)
                        .contentType(MediaType.APPLICATION_JSON).content("""{"statuses":["$value"]}"""))
                        .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                }
            }
        }
    }
    given("실제 OpenAPI의 어드민 출결 정정 및 조회 스키마") {
        then("새 입력 enum은 시간 구간을 제거하고 이전 응답 enum은 호환한다") {
            val doc = JsonMapper.builder().build().readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
            val field = doc.path("components").path("schemas").path("OverrideAttendanceRequest").path("properties").path("statuses").path("items")
            val schema = if (field.has("\$ref")) doc.at(field.path("\$ref").asText().removePrefix("#")) else field
            schema.path("enum").map { it.asText() }.toSet() shouldBe setOf("UNDECIDED", "PRESENT", "LATE", "EARLY_LEAVE", "ABSENT", "EXCUSED_ABSENCE")
            val response = doc.path("components").path("schemas").path("AdminAttendanceRow").path("properties").path("status")
            val responseSchema = if (response.has("\$ref")) doc.at(response.path("\$ref").asText().removePrefix("#")) else response
            check("EARLY_LEAVE_THREE_HOUR" in responseSchema.path("enum").map { it.asText() })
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
