package backend.yappplus.attendance

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.connection-timeout=1000",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceListAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("풀 크기 1 환경에서 운영진이 출석 목록을 요청하면") {
        then("출석 미생성 회원을 포함해 페이지가 이어지고 DB 장애는 문서화된 503으로 변환한다") {
            AttendanceListHttpFixture(jdbc, staffAuth).use { f ->
                val mapper = JsonMapper.builder().build()
                val first = mapper.readTree(mvc.perform(get(f.path).param("size", "1")
                    .header(HttpHeaders.AUTHORIZATION, f.auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].membershipId").value(f.memberships[0]))
                    .andExpect(jsonPath("$.items[0].status").value("UNDECIDED"))
                    .andReturn().response.contentAsString)
                first.path("nextCursor").asLong() shouldBe f.memberships[0]
                mvc.perform(get(f.path).param("size", "1").param("cursor", first.path("nextCursor").asText())
                    .header(HttpHeaders.AUTHORIZATION, f.auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].membershipId").value(f.memberships[1]))
                    .andExpect(jsonPath("$.nextCursor").doesNotExist())
                mvc.perform(get(f.path).param("size", "0").header(HttpHeaders.AUTHORIZATION, f.auth))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REQUEST"))
                jdbc.execute("ALTER TABLE attendance_report_submissions RENAME TO attendance_list_test_unavailable")
                try {
                    mvc.perform(get(f.path).header(HttpHeaders.AUTHORIZATION, f.auth))
                        .andExpect(status().isServiceUnavailable)
                        .andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                } finally {
                    jdbc.execute("ALTER TABLE attendance_list_test_unavailable RENAME TO attendance_report_submissions")
                }
                val docs = mapper.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                    .andReturn().response.contentAsString)
                val operation = docs.path("paths").path("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance").path("get")
                operation.path("responses").has("503") shouldBe true
                docs.path("components").path("schemas").path("AdminAttendanceRow")
                    .path("properties").path("attendanceRegistered").path("type").asText() shouldBe "boolean"
                operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe
                    setOf("generationId", "sessionId", "cursor", "size")
            }
        }
    }
})

private class AttendanceListHttpFixture(private val jdbc: JdbcTemplate, staffAuth: StaffAuthenticationService) : AutoCloseable {
    private val marker = UUID.randomUUID().toString()
    private val login = "list-$marker"
    private val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, login)!!
    private val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (82168,'목록 HTTP','2026-01-01','2026-12-31') RETURNING id", Long::class.java)!!
    private val start = Instant.parse("2026-11-21T04:00:00Z")
    private val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'목록 HTTP 세션','REGULAR',?,?,'장소') RETURNING id", Long::class.java, generation, Timestamp.from(start), Timestamp.from(start.plusSeconds(7200)))!!
    private val users = List(2) { index ->
        jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('목록 회원',?,'APPLE',?) RETURNING id", Long::class.java, "+82108216800${index + 1}", "$marker-$index")!!
    }
    val memberships = users.map { user ->
        jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER','PM',CURRENT_DATE,now()) RETURNING id", Long::class.java, user, generation)!!
    }
    val path = "/api/admin/generations/$generation/sessions/$session/attendance"
    val auth = "Bearer ${staffAuth.login(StaffLoginCommand(login, "test-password")).accessToken}"
    override fun close() {
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE generation_id=?", generation)
        users.forEach { jdbc.update("DELETE FROM users WHERE id=?", it) }
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
        jdbc.update("DELETE FROM staff WHERE id=?", staff)
    }
}
