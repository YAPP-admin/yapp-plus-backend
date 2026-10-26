package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserWithdrawalAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val authentication: AccessTokenAuthenticationPort,
    private val staffAuthentication: StaffAuthenticationService,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val ids = mutableListOf<Long>()
    val staffIds = mutableListOf<Long>()
    afterSpec {
        ids.forEach { id ->
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", id)
            jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM members WHERE user_id = ?", id)
            jdbc.update("DELETE FROM users WHERE id = ?", id)
        }
        staffIds.forEach { id ->
            jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", id)
            jdbc.update("DELETE FROM staff WHERE id = ?", id)
        }
    }

    given("서로 다른 두 세션이 있는 심사 대기 계정") {
        val user = users.create("HTTP 탈퇴 검증", "+821099990079", OidcIdentity(OidcProvider.KAKAO, "withdrawal-http-subject", null))
        ids += user.id
        val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, user.id)!!
        jdbc.update("INSERT INTO member_review_histories (member_id, event_type, rejection_reason) VALUES (?, 'REJECTED', 'Staff 보존 사유')", memberId)
        val staffLoginId = "withdrawal-staff-${user.id}"
        val staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, staffLoginId,
        )!!
        staffIds += staffId
        val staffToken = staffAuthentication.login(StaffLoginCommand(staffLoginId, "test-password")).accessToken
        val first = sessions.issue(user.id, Instant.now())
        val second = sessions.issue(user.id, Instant.now())
        val logoutOnly = sessions.issue(user.id, Instant.now())

        then("현재 세션 로그아웃은 반복해도 204이며 다른 세션은 유지한다") {
            repeat(2) {
                mockMvc.perform(delete("/api/auth/sessions/current")
                    .contentType("application/json")
                    .content("{\"refreshToken\":\"${logoutOnly.refreshToken}\"}"))
                    .andExpect(status().isNoContent)
            }
            authentication.authenticate(logoutOnly.accessToken, Instant.now()) shouldBe null
            authentication.authenticate(first.accessToken, Instant.now()) shouldBe backend.yappplus.user.UserId(user.id)
            authentication.authenticate(second.accessToken, Instant.now()) shouldBe backend.yappplus.user.UserId(user.id)
        }

        `when`("첫 세션으로 통합 탈퇴를 요청하면") {
            then("204를 반환하고 두 세션의 다음 요청을 모두 401로 거절한다") {
                mockMvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${first.accessToken}"))
                    .andExpect(status().isNoContent)
                listOf(first, second).forEach { session ->
                    mockMvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${session.accessToken}"))
                        .andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                }
                jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean::class.java, user.id) shouldBe true
                mockMvc.perform(get("/api/admin/users/${user.id}/retained-history")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].reason").value("Staff 보존 사유"))
                    .andExpect(jsonPath("$.items[0].sourceType").value("MEMBER_REVIEW"))
                mockMvc.perform(get("/api/admin/users/${user.id}/retained-history"))
                    .andExpect(status().isUnauthorized)
                mockMvc.perform(get("/api/admin/users/9223372036854775807/retained-history")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"))
            }
        }
    }
})
