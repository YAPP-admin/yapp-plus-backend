package backend.yappplus.staff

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://admin.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class StaffAuthAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbcTemplate: JdbcTemplate,
    private val objectMapper: ObjectMapper,
) : BehaviorSpec({
    beforeSpec {
        insertStaff(jdbcTemplate, "acceptance-staff", "correct-password")
    }

    given("독립 Staff 계정") {
        `when`("아이디와 비밀번호로 로그인하면") {
            val response = login(mockMvc, "acceptance-staff", "correct-password")
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.staff.displayName").value("얍 운영진"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty)
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("correct-password"))))
                .andReturn()
            val accessToken = objectMapper.readTree(response.response.contentAsString)["accessToken"].asText()

            then("같은 token으로 모든 기수의 어드민 API에 접근한다") {
                val firstGeneration = insertGeneration(jdbcTemplate, 9101)
                val secondGeneration = insertGeneration(jdbcTemplate, 9102)

                mockMvc.perform(get("/api/admin/generations/$firstGeneration/sessions").staffBearer(accessToken))
                    .andExpect(status().isOk)
                mockMvc.perform(get("/api/admin/generations/$secondGeneration/sessions").staffBearer(accessToken))
                    .andExpect(status().isOk)
            }

            then("Staff token으로 일반 사용자 API에 접근하지 못한다") {
                mockMvc.perform(get("/api/sessions/current-week").staffBearer(accessToken))
                    .andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            }

            then("운영진 계정 관리 API는 존재하지 않는다") {
                mockMvc.perform(post("/api/admin/generations/1/staff").staffBearer(accessToken))
                    .andExpect(status().isNotFound)
            }
        }
    }

    given("잘못된 Staff 자격 증명") {
        then("계정 없음과 비밀번호 불일치를 같은 오류로 반환한다") {
            login(mockMvc, "acceptance-staff", "wrong-password")
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            login(mockMvc, "unknown-staff", "wrong-password")
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
        }
    }

    given("일반 User access token") {
        val userId = insertUser(jdbcTemplate)
        insertUserSession(jdbcTemplate, userId, "user-access-token")

        then("어드민 namespace에서 거부한다") {
            mockMvc.perform(
                get("/api/admin/membership-approvals")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer user-access-token"),
            )
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
        }
    }

    given("대기와 거절 상태의 가입 심사 회원") {
        val token = objectMapper.readTree(
            login(mockMvc, "acceptance-staff", "correct-password").andReturn().response.contentAsString,
        )["accessToken"].asText()
        val staffId = jdbcTemplate.queryForObject("SELECT id FROM staff WHERE login_id = 'acceptance-staff'", Long::class.java)!!
        val subject = "approval-list-${UUID.randomUUID()}"
        val phoneSuffix = (UUID.randomUUID().mostSignificantBits ushr 1) % 100_000_000
        val pendingUser = jdbcTemplate.queryForObject(
            "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('대기회원', ?, 'APPLE', ?) RETURNING id",
            Long::class.java, "+8210%08d".format(phoneSuffix), "$subject-pending",
        )!!
        val rejectedUser = jdbcTemplate.queryForObject(
            "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('거절회원', ?, 'APPLE', ?) RETURNING id",
            Long::class.java, "+8210%08d".format((phoneSuffix + 1) % 100_000_000), "$subject-rejected",
        )!!
        val pendingMember = jdbcTemplate.queryForObject("INSERT INTO members (user_id) VALUES (?) RETURNING id", Long::class.java, pendingUser)!!
        val rejectedMember = jdbcTemplate.queryForObject(
            "INSERT INTO members (user_id, review_status, review_source, reviewed_by_staff_id, reviewed_at, rejection_reason) VALUES (?, 'REJECTED', 'STAFF', ?, CURRENT_TIMESTAMP, '내부 사유') RETURNING id",
            Long::class.java, rejectedUser, staffId,
        )!!
        then("Staff는 두 상태를 구분해 조회하고 거절 사유는 목록에서 받지 않는다") {
            val body = mockMvc.perform(get("/api/admin/membership-approvals").staffBearer(token))
                .andExpect(status().isOk).andReturn().response.contentAsString
            val items = objectMapper.readTree(body)["items"]
            items.any { it["memberId"].asLong() == pendingMember && it["reviewStatus"].asText() == "PENDING" } shouldBe true
            items.any { it["memberId"].asLong() == rejectedMember && it["reviewStatus"].asText() == "REJECTED" } shouldBe true
            body.contains("내부 사유") shouldBe false
            val filtered = mockMvc.perform(get("/api/admin/membership-approvals").param("reviewStatus", "REJECTED").staffBearer(token))
                .andExpect(status().isOk).andReturn().response.contentAsString
            val filteredItems = objectMapper.readTree(filtered)["items"]
            filteredItems.any { it["memberId"].asLong() == rejectedMember } shouldBe true
            filteredItems.any { it["memberId"].asLong() == pendingMember } shouldBe false
        }
        then("잘못된 상태 필터와 cursor는 400이고 인증 없는 요청은 401이다") {
            mockMvc.perform(get("/api/admin/membership-approvals").param("reviewStatus", "APPROVED").staffBearer(token))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
            mockMvc.perform(get("/api/admin/membership-approvals").param("cursor", "invalid").staffBearer(token))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_MEMBER_REQUEST"))
            mockMvc.perform(get("/api/admin/membership-approvals"))
                .andExpect(status().isUnauthorized)
        }
    }

    given("로그인한 Staff와 게시된 공지") {
        val accessToken = objectMapper.readTree(
            login(mockMvc, "acceptance-staff", "correct-password").andReturn().response.contentAsString,
        )["accessToken"].asText()
        val generationId = insertGeneration(jdbcTemplate, 9103)
        val staffId = jdbcTemplate.queryForObject("SELECT id FROM staff WHERE login_id = 'acceptance-staff'", Long::class.java)!!
        val postId = jdbcTemplate.queryForObject(
            """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group, title,
                content_markdown, published_at, created_at, updated_at)
                VALUES (?, ?, 'SESSION', 'GROUP', 'ALL_USERS', '삭제할 공지', '본문', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(),
            Long::class.java, generationId, staffId,
        )!!

        `when`("공지를 두 번 삭제하면") {
            mockMvc.perform(delete("/api/admin/generations/$generationId/posts/$postId").staffBearer(accessToken))
                .andExpect(status().isNoContent)
            mockMvc.perform(delete("/api/admin/generations/$generationId/posts/$postId").staffBearer(accessToken))
                .andExpect(status().isNoContent)

            then("관리자 상세에서 숨기고 삭제 감사 정보를 보존한다") {
                mockMvc.perform(get("/api/admin/generations/$generationId/posts/$postId").staffBearer(accessToken))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                org.junit.jupiter.api.Assertions.assertNotNull(jdbcTemplate.queryForObject(
                    "SELECT deleted_at FROM posts WHERE id = ?", java.sql.Timestamp::class.java, postId,
                ))
            }
        }
    }

    given("Staff 로그인 공개 경로") {
        then("정확한 POST 경로 외에는 인증 우회를 허용하지 않는다") {
            mockMvc.perform(post("/api/admin/auth/sessions/"))
                .andExpect(status().isUnauthorized)
            mockMvc.perform(get("/api/admin/auth/sessions"))
                .andExpect(status().isUnauthorized)
        }
    }

    given("로그인한 Staff의 현재 세션") {
        val response = login(mockMvc, "acceptance-staff", "correct-password").andReturn()
        val accessToken = objectMapper.readTree(response.response.contentAsString)["accessToken"].asText()

        `when`("로그아웃하면") {
            mockMvc.perform(delete("/api/admin/auth/sessions/current").staffBearer(accessToken))
                .andExpect(status().isNoContent)

            then("같은 token을 다시 사용할 수 없다") {
                mockMvc.perform(get("/api/admin/membership-approvals").staffBearer(accessToken))
                    .andExpect(status().isUnauthorized)
            }
        }
    }
})

private fun login(mockMvc: MockMvc, loginId: String, password: String) = mockMvc.perform(
    post("/api/admin/auth/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""{"loginId":"$loginId","password":"$password"}"""),
)

private fun org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder.staffBearer(token: String) =
    header(HttpHeaders.AUTHORIZATION, "Bearer $token")

private fun insertStaff(jdbcTemplate: JdbcTemplate, loginId: String, password: String): Long =
    jdbcTemplate.queryForObject(
        "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt(?, gen_salt('bf', 12))) RETURNING id",
        Long::class.java,
        loginId,
        password,
    )!!

private fun insertGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
    Long::class.java,
    number,
    "$number 기",
    LocalDate.of(2000 + (number - 9100) * 2, 1, 1),
    LocalDate.of(2000 + (number - 9100) * 2, 6, 30),
)!!

private fun insertUser(jdbcTemplate: JdbcTemplate): Long = jdbcTemplate.queryForObject(
    "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('사용자', '+821099999901', 'KAKAO', 'staff-isolation-user') RETURNING id",
    Long::class.java,
)!!

private fun insertUserSession(jdbcTemplate: JdbcTemplate, userId: Long, accessToken: String) {
    jdbcTemplate.update(
        """
        INSERT INTO auth_sessions (
            session_id, user_id, access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at
        ) VALUES (?, ?, ?, ?, ?, ?)
        """.trimIndent(),
        UUID.randomUUID(),
        userId,
        sha256(accessToken),
        sha256("refresh-$accessToken"),
        Timestamp.from(Instant.parse("2099-01-01T00:00:00Z")),
        Timestamp.from(Instant.parse("2099-02-01T00:00:00Z")),
    )
}

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
