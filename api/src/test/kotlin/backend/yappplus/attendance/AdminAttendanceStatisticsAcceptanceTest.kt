package backend.yappplus.attendance

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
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

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceStatisticsAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("마감된 결석 기록이 있는 승인 PLAYER") {
        then("Staff HTTP 조회가 목록과 사건별 감점을 같은 값으로 반환한다") {
            val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                VALUES (83001, '통계 인수 기수', DATE '2050-01-01', DATE '2050-02-28') RETURNING id""".trimIndent(), Long::class.java)!!
            val staffId = jdbc.queryForObject("""INSERT INTO staff(login_id, password_hash)
                VALUES ('statistics-acceptance-staff', '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(),
                Long::class.java)!!
            val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
                VALUES ('통계회원', '+821088883001', 'APPLE', 'statistics-acceptance') RETURNING id""".trimIndent(),
                Long::class.java)!!
            val memberId = jdbc.queryForObject("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
                VALUES (?, 'APPROVED', 'STAFF', 'PLAYER', ?, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java,
                userId, staffId)!!
            val membershipId = jdbc.queryForObject("""INSERT INTO memberships(user_id, member_id, generation_id, joined_as,
                status, position, joined_at, status_changed_at) VALUES (?, ?, ?, 'PLAYER', 'PLAYER', 'PM',
                TIMESTAMPTZ '2050-01-01 00:00:00+09', TIMESTAMPTZ '2050-01-01 00:00:00+09') RETURNING id""".trimIndent(),
                Long::class.java, userId, memberId, generationId)!!
            val sessionId = jdbc.queryForObject("""INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at,
                location_name, location_url, attendance_closed_at) VALUES (?, '결석 세션', 'REGULAR',
                TIMESTAMPTZ '2050-01-17 14:00:00+09', TIMESTAMPTZ '2050-01-17 18:00:00+09', '장소',
                'https://example.com', TIMESTAMPTZ '2050-01-17 19:00:00+09') RETURNING id""".trimIndent(),
                Long::class.java, generationId)!!
            jdbc.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, score_delta)
                VALUES (?, ?, ?, 'ABSENT', -20)""".trimIndent(), generationId, sessionId, membershipId)
            try {
                val token = staffAuth.login(StaffLoginCommand("statistics-acceptance-staff", "test-password")).accessToken
                val path = "/api/admin/generations/$generationId/attendance-statistics"
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                mvc.perform(get(path).param("position", "PM").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].membershipId").value(membershipId))
                    .andExpect(jsonPath("$.items[0].totalScore").value(80))
                    .andExpect(jsonPath("$.items[0].absentCount").value(1))
                mvc.perform(get("/api/admin/generations/$generationId/memberships/$membershipId/attendance-statistics")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.deductions[0].sessionId").value(sessionId))
                    .andExpect(jsonPath("$.deductions[0].status").value("ABSENT"))
                    .andExpect(jsonPath("$.deductions[0].delta").value(-20))
                mvc.perform(get(path).param("position", "UNKNOWN").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            } finally {
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)
                jdbc.update("DELETE FROM attendance_records WHERE session_id = ?", sessionId)
                jdbc.update("DELETE FROM sessions WHERE id = ?", sessionId)
                jdbc.update("DELETE FROM memberships WHERE id = ?", membershipId)
                jdbc.update("DELETE FROM members WHERE id = ?", memberId)
                jdbc.update("DELETE FROM users WHERE id = ?", userId)
                jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
                jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
            }
        }
    }
})
