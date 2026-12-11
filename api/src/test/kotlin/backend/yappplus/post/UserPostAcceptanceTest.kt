package backend.yappplus.post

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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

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
internal class UserPostAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("Membership이 없는 승인 Member와 과거 ALL_USERS 공지") {
        val marker = UUID.randomUUID().toString().replace("-", "").take(12)
        val phone = "+8210" + java.util.Random().nextInt(100_000_000).toString().padStart(8, '0')
        val userId = jdbc.queryForObject(
            "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('공지 독자', ?, 'KAKAO', ?) RETURNING id",
            Long::class.java, phone, "post-$marker",
        )!!
        val staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
            Long::class.java, "post-$marker",
        )!!
        jdbc.update(
            "INSERT INTO members (user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at) VALUES (?, 'APPROVED', 'STAFF', 'PLAYER', ?, CURRENT_TIMESTAMP)",
            userId, staffId,
        )
        val generationId = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
            Long::class.java, 9000 + (userId % 1000).toInt(), "공지 테스트 $marker", LocalDate.of(2090, 1, 1), LocalDate.of(2090, 6, 30),
        )!!
        val now = Timestamp.from(Instant.now())
        val allUsersPostId = jdbc.queryForObject(
            """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group,
                   title, content_markdown, published_at, created_at, updated_at)
               VALUES (?, ?, 'SESSION', 'GROUP', 'ALL_USERS', '전체 공지', '본문', ?, ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, staffId, now, now, now,
        )!!
        val token = "post-token-$marker"
        val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        val refreshHash = MessageDigest.getInstance("SHA-256").digest("refresh-$token".toByteArray()).joinToString("") { "%02x".format(it) }
        jdbc.update(
            """INSERT INTO auth_sessions
               (session_id, user_id, access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at)
               VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(),
            UUID.randomUUID(), userId, hash, refreshHash, Timestamp.from(Instant.now().plusSeconds(3600)),
            Timestamp.from(Instant.now().plusSeconds(7200)),
        )

        then("인증된 회원은 발행 snapshot이 없어도 과거 전체 공지를 조회한다") {
            mockMvc.perform(get("/api/posts").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.totalPostCount").value(1))
                .andExpect(jsonPath("$.items[0].postId").value(allUsersPostId))
                .andExpect(jsonPath("$.items[0].type").value("SESSION"))
        }

        then("상세 조회는 본문과 읽음 여부를 반환하고 ack를 생성하지 않는다") {
            mockMvc.perform(get("/api/posts/$allUsersPostId").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.postId").value(allUsersPostId))
                .andExpect(jsonPath("$.contentMarkdown").value("본문"))
                .andExpect(jsonPath("$.assignment").value(null as String?))
                .andExpect(jsonPath("$.images.length()").value(0))
                .andExpect(jsonPath("$.readCount").value(0))
                .andExpect(jsonPath("$.read").value(false))
            jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, allUsersPostId) shouldBe 0
        }

        `when`("승인 회원이 과거 전체 공지를 명시적으로 두 번 읽음 처리하면") {
            then("두 요청 모두 204 무본문이고 상세의 read와 현재 readCount만 바뀐다") {
                repeat(2) {
                    mockMvc.perform(put("/api/posts/$allUsersPostId/read").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                        .andExpect(status().isNoContent)
                        .andExpect { result -> result.response.contentAsString shouldBe "" }
                        .andExpect { result -> result.response.contentType shouldBe null }
                }
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, allUsersPostId) shouldBe 1
                mockMvc.perform(get("/api/posts/$allUsersPostId").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.read").value(true))
                    .andExpect(jsonPath("$.readCount").value(1))
            }
        }

        `when`("기존 정적 수신 공지가 있고 모든 Membership이 탈퇴 상태가 되면") {
            val staticPostId = jdbc.queryForObject(
                """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group,
                       title, content_markdown, published_at, created_at, updated_at)
                   VALUES (?, ?, 'OPERATION', 'GROUP', 'PLAYER', '정적 공지', '본문', ?, ?, ?) RETURNING id""".trimIndent(),
                Long::class.java, generationId, staffId, now, now, now,
            )!!
            jdbc.update("INSERT INTO post_recipients (post_id, user_id, name_at_publish) VALUES (?, ?, '공지 독자')", staticPostId, userId)
            jdbc.update(
                """INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at, withdrawn_at)
                   VALUES (?, ?, 'PLAYER', 'WITHDRAWN', 'PM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""".trimIndent(),
                userId, generationId,
            )
            then("전체 유형과 정적 그룹 유형 모두 목록과 건수에서 제외한다") {
                mockMvc.perform(get("/api/posts").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.totalPostCount").value(0))
                    .andExpect(jsonPath("$.items.length()").value(0))
                mockMvc.perform(get("/api/posts?type=OPERATION").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.totalPostCount").value(0))
                mockMvc.perform(get("/api/posts/$allUsersPostId").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                mockMvc.perform(put("/api/posts/$allUsersPostId/read").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, allUsersPostId) shouldBe 1
                mockMvc.perform(get("/api/posts/$staticPostId").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNotFound)
            }
        }
    }
})
