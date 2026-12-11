package backend.yappplus.member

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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminMemberManagementAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
    private val mapper: tools.jackson.databind.ObjectMapper,
) : BehaviorSpec({
    given("선택 기수의 승인된 OB 회원과 유효한 Staff 토큰") {
        then("조회·정정 HTTP 계약과 권한·감사 이력을 제공한다") {
            val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                VALUES (81001, '관리 인수 기수', DATE '2040-01-01', DATE '2040-12-31') RETURNING id""".trimIndent(), Long::class.java)!!
            val staffId = jdbc.queryForObject("""INSERT INTO staff(login_id, password_hash)
                VALUES ('member-acceptance-staff', '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(), Long::class.java)!!
            val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject, created_at)
                VALUES ('관리회원', '+821088881001', 'APPLE', 'member-acceptance', ?) RETURNING id""".trimIndent(),
                Long::class.java, Timestamp.from(Instant.parse("2026-10-01T15:00:00Z")))!!
            val memberId = jdbc.queryForObject("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
                VALUES (?, 'APPROVED', 'STAFF', 'OB', ?, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java, userId, staffId)!!
            val membershipId = jdbc.queryForObject("""INSERT INTO memberships(user_id, member_id, generation_id, joined_as, status, joined_at, status_changed_at)
                VALUES (?, ?, ?, 'OB', 'OB', TIMESTAMPTZ '2040-01-01 00:00:00+09', TIMESTAMPTZ '2040-01-01 00:00:00+09') RETURNING id""".trimIndent(),
                Long::class.java, userId, memberId, generationId)!!
            try {
                val token = staffAuth.login(StaffLoginCommand("member-acceptance-staff", "test-password")).accessToken
                val path = "/api/admin/generations/$generationId/members"
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].memberId").value(memberId))
                    .andExpect(jsonPath("$.items[0].attendanceScore").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.items[0].signedUpDate").value("2026.10.02"))
                mvc.perform(put("$path/$memberId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType("application/json").content("""{"status":"PLAYER","expectedRevision":0}"""))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                mvc.perform(put("$path/$memberId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType("application/json").content("""{"position":null,"status":"PLAYER","expectedRevision":0}"""))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.attendanceScore").value(100))
                    .andExpect(jsonPath("$.revision").value(1))
                    .andExpect(jsonPath("$.changes[0].field").value("STATUS"))
                mvc.perform(put("$path/$memberId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType("application/json").content("""{"position":null,"status":"OB","expectedRevision":0}"""))
                    .andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("MEMBER_UPDATE_CONFLICT"))
            } finally {
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)
                jdbc.update("DELETE FROM membership_admin_changes WHERE membership_id = ?", membershipId)
                jdbc.update("DELETE FROM membership_status_histories WHERE membership_id = ?", membershipId)
                jdbc.update("DELETE FROM memberships WHERE id = ?", membershipId)
                jdbc.update("DELETE FROM members WHERE id = ?", memberId)
                jdbc.update("DELETE FROM users WHERE id = ?", userId)
                jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
                jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
            }
        }
    }

    given("같은 시각에 가입한 회원 21명") {
        then("Member ID 역순으로 20명과 다음 한 명을 중복 없이 반환하고 필터가 다른 커서를 거부한다") {
            val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                VALUES (81002, '목록 인수 기수', DATE '2041-01-01', DATE '2041-12-31') RETURNING id""".trimIndent(), Long::class.java)!!
            val staffId = jdbc.queryForObject("""INSERT INTO staff(login_id, password_hash)
                VALUES ('member-page-staff', '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(), Long::class.java)!!
            val userIds = mutableListOf<Long>()
            val memberIds = mutableListOf<Long>()
            val membershipIds = mutableListOf<Long>()
            try {
                repeat(21) { index ->
                    val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject, created_at)
                        VALUES ('목록회원', ?, 'APPLE', ?, TIMESTAMPTZ '2026-10-01 15:00:00+00') RETURNING id""".trimIndent(),
                        Long::class.java, "+82108889${index.toString().padStart(4, '0')}", "member-page-$index")!!
                    userIds += userId
                    val memberId = jdbc.queryForObject("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
                        VALUES (?, 'APPROVED', 'STAFF', 'OB', ?, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java, userId, staffId)!!
                    memberIds += memberId
                    membershipIds += jdbc.queryForObject("""INSERT INTO memberships(user_id, member_id, generation_id, joined_as, status, joined_at, status_changed_at)
                        VALUES (?, ?, ?, 'OB', 'OB', TIMESTAMPTZ '2041-01-01 00:00:00+09', TIMESTAMPTZ '2041-01-01 00:00:00+09') RETURNING id""".trimIndent(),
                        Long::class.java, userId, memberId, generationId)!!
                }
                val token = staffAuth.login(StaffLoginCommand("member-page-staff", "test-password")).accessToken
                val path = "/api/admin/generations/$generationId/members"
                val first = mapper.readTree(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn().response.contentAsString)
                first["items"].size() shouldBe 20
                val cursor = first["nextCursor"].asText()
                val second = mapper.readTree(mvc.perform(get(path).param("cursor", cursor)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn().response.contentAsString)
                second["items"].size() shouldBe 1
                second["items"][0]["memberId"].longValue() shouldBe memberIds.first()
                mvc.perform(get(path).param("cursor", cursor).param("name", "다른 이름")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_MEMBER_CURSOR"))
            } finally {
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)
                membershipIds.forEach { jdbc.update("DELETE FROM memberships WHERE id = ?", it) }
                memberIds.forEach { jdbc.update("DELETE FROM members WHERE id = ?", it) }
                userIds.forEach { jdbc.update("DELETE FROM users WHERE id = ?", it) }
                jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
                jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
            }
        }
    }
})
