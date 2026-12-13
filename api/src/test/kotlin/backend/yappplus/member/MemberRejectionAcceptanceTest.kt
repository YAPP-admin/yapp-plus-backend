package backend.yappplus.member

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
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
internal class MemberRejectionAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val mapper: ObjectMapper,
) : BehaviorSpec({
    fun hash(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
    fun body(reason: Any?): String = mapper.writeValueAsString(mapOf("reason" to reason))
    fun fixture(action: (RejectionFixture) -> Unit) {
        val marker = UUID.randomUUID().toString()
        val staffId = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, "reject-$marker")!!
        val userId = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('반려 테스트 회원','+821055559980','GOOGLE',?) RETURNING id", Long::class.java, marker)!!
        val memberId = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, userId)!!
        val token = "staff-$marker"
        jdbc.update("INSERT INTO staff_sessions(session_id,staff_id,access_token_hash,created_at) VALUES (?,?,?,now())", UUID.randomUUID(), staffId, hash(token))
        try { action(RejectionFixture(staffId, userId, memberId, token)) } finally {
            jdbc.update("DELETE FROM member_review_histories WHERE member_id = ?", memberId)
            jdbc.update("DELETE FROM members WHERE id = ?", memberId)
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", userId)
            jdbc.update("DELETE FROM users WHERE id = ?", userId)
            jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)
            jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
        }
    }
    fun reject(f: RejectionFixture, json: String) = mvc.perform(post(f.path)
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}").contentType(MediaType.APPLICATION_JSON).content(json))
    fun unchanged(f: RejectionFixture) {
        jdbc.queryForObject("SELECT review_status FROM members WHERE id = ?", String::class.java, f.memberId) shouldBe "PENDING"
        jdbc.queryForObject("SELECT COUNT(*) FROM member_review_histories WHERE member_id = ?", Long::class.java, f.memberId) shouldBe 0L
    }

    given("반려 사유 입력 HTTP 계약") {
        then("누락 null 빈 값과 Unicode 공백만 있는 사유는 고정 입력 안내로 거절한다") {
            fixture { f ->
                (listOf("{}", body(null)) + listOf("", "  ", "\t\r\n", "\u2003\u00a0").map(::body)).forEach { json ->
                    reject(f, json).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                        .andExpect(jsonPath("$.message").value("반려 사유를 입력해 주세요."))
                }
                unchanged(f)
            }
        }

        then("숫자 boolean 배열 객체를 문자열로 변환하지 않고 타입 안내를 반환한다") {
            fixture { f ->
                listOf(123, true, listOf("사유"), mapOf("value" to "사유")).forEach { reason ->
                    reject(f, body(reason)).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                        .andExpect(jsonPath("$.message").value("반려 사유는 문자열로 입력해 주세요."))
                }
                unchanged(f)
            }
        }

        then("정규화 후 2001 코드포인트는 고정 길이 안내를 반환한다") {
            fixture { f ->
                listOf("가", "😀").forEach { unit ->
                    reject(f, body(" ${unit.repeat(2001)} ")).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                        .andExpect(jsonPath("$.message").value("반려 사유는 2,000자 이하로 입력해 주세요."))
                }
                unchanged(f)
            }
        }

        then("금지 제어문자는 앞뒤에 있어도 고정 문자 안내로 거절한다") {
            fixture { f ->
                listOf(0, 1, 12, 31, 127, 133, 159).forEach { point ->
                    reject(f, body("${point.toChar()}사유")).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                        .andExpect(jsonPath("$.message").value("반려 사유에 허용되지 않는 문자가 포함되어 있습니다."))
                }
                unchanged(f)
            }
        }

        then("잘못된 JSON과 단독 surrogate는 파서 원문 없이 요청 형식 안내를 반환한다") {
            fixture { f ->
                listOf("{", "{\"reason\":", "{\"reason\":\"사유\",}", "{\"reason\":\"사유\"}{}", "[]", "null", "",
                    "{\"reason\":\"\\ud800\"}", "{\"reason\":\"\\udc00\"}").forEach { json ->
                    reject(f, json).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
                        .andExpect(jsonPath("$.message").value("요청 형식을 확인해 주세요."))
                }
                unchanged(f)
            }
        }

        then("정규화한 개행 탭 특수문자 이모지를 응답 저장 감사 상세에 동일하게 기록한다") {
            fixture { f ->
                val expected = "첫째\n둘째\n셋째\t!@#$%^&*😀"
                reject(f, body("\u2003 첫째\r\n둘째\r셋째\t!@#$%^&*😀 \u00a0"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.reviewStatus").value("REJECTED"))
                    .andExpect(jsonPath("$.rejectionReason").value(expected))
                jdbc.queryForObject("SELECT rejection_reason FROM members WHERE id = ?", String::class.java, f.memberId) shouldBe expected
                jdbc.queryForObject("SELECT rejection_reason FROM member_review_histories WHERE member_id = ?", String::class.java, f.memberId) shouldBe expected
                mvc.perform(get("/api/admin/membership-approvals/${f.memberId}").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.rejectionReason").value(expected))
                reject(f, body("다시 반려")).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("MEMBER_CONFLICT"))
                jdbc.queryForObject("SELECT COUNT(*) FROM member_review_histories WHERE member_id = ?", Long::class.java, f.memberId) shouldBe 1L
            }
        }

        then("원문 2000자를 넘어도 trim과 개행 통일 후 2000이면 접수한다") {
            fixture { f ->
                val expected = "가".repeat(1998) + "\n끝"
                reject(f, body("  " + "가".repeat(1998) + "\r\n끝  "))
                    .andExpect(status().isOk).andExpect(jsonPath("$.rejectionReason").value(expected))
                jdbc.queryForObject("SELECT CHAR_LENGTH(rejection_reason) FROM members WHERE id = ?", Int::class.java, f.memberId) shouldBe 2000
            }
        }

        then("UTF16 4000자인 이모지 2000개를 저장하고 그대로 반환한다") {
            fixture { f ->
                val expected = "😀".repeat(2000)
                reject(f, body(" $expected ")).andExpect(status().isOk)
                    .andExpect(jsonPath("$.rejectionReason").value(expected))
                jdbc.queryForObject("SELECT CHAR_LENGTH(rejection_reason) FROM members WHERE id = ?", Int::class.java, f.memberId) shouldBe 2000
                jdbc.queryForObject("SELECT rejection_reason FROM member_review_histories WHERE member_id = ?", String::class.java, f.memberId) shouldBe expected
            }
        }

        then("토큰 없음 무효 토큰 일반 사용자 토큰은 STAFF 인증 실패로 거절한다") {
            fixture { f ->
                val userToken = "user-${UUID.randomUUID()}"
                jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
                    UUID.randomUUID(), f.userId, hash(userToken), hash("refresh-$userToken"), Timestamp.from(Instant.parse("2099-01-01T00:00:00Z")), Timestamp.from(Instant.parse("2099-02-01T00:00:00Z")))
                listOf(null, "invalid", userToken).forEach { token ->
                    val request = post(f.path).contentType(MediaType.APPLICATION_JSON).content(body("사유"))
                    token?.let { request.header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
                    mvc.perform(request).andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                }
                unchanged(f)
            }
        }
    }
})

private data class RejectionFixture(val staffId: Long, val userId: Long, val memberId: Long, val token: String) {
    val path: String get() = "/api/admin/membership-approvals/$memberId/reject"
}
