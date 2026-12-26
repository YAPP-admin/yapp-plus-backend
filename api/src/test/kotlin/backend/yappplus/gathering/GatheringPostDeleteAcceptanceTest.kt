package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.user.OidcProvider
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

private const val POST_PATH = "/api/gatherings/{gatheringId}/posts/{postId}"
private const val ACTIVITY_PATH = "/api/gatherings/{gatheringId}/activity"

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, GatheringPostDeleteClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class GatheringPostDeleteAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    users: UserPort,
    sessions: SessionPort,
    clock: Clock,
) : BehaviorSpec({
    val now = clock.instant().atOffset(ZoneOffset.UTC)
    val fixture = PostDeleteFixture(jdbc, users, sessions, now)

    given("COM-03 한 주차의 인증 글 두 건을 작성자가 차례로 삭제할 때") {
        then("첫 삭제 후 인증 상태를 유지하고 마지막 삭제 후 미인증으로 돌린다") {
            val leader = fixture.user(1)
            val member = fixture.user(2)
            val gathering = fixture.gathering(leader, member)
            val first = fixture.post(gathering, member)
            val last = fixture.post(gathering, leader)
            val auth = fixture.authorization(member)
            val activity = get(ACTIVITY_PATH, gathering).header(HttpHeaders.AUTHORIZATION, auth)
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", first, leader)
            jdbc.update(
                """
                INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at)
                VALUES (?, ?, '댓글', ?)
                """.trimIndent(), first, leader, now,
            )

            mvc.perform(fixture.deletePost(gathering, first, auth))
                .andExpect(status().isNoContent).andExpect(content().string(""))
            mvc.perform(activity).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(true))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(last))
            mvc.perform(get(POST_PATH, gathering, first).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            mvc.perform(put("$POST_PATH/likes/me", gathering, first).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isNotFound)

            mvc.perform(fixture.deletePost(gathering, first, auth))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            fixture.deletedAt(first)?.toInstant() shouldBe now.toInstant()
            mvc.perform(fixture.deletePost(gathering, last, fixture.authorization(leader)))
                .andExpect(status().isNoContent)
            mvc.perform(activity).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(false))
                .andExpect(jsonPath("$.items.length()").value(0))
        }
    }

    given("MEM-05 승인·참여·작성자 권한이나 소모임 소속이 맞지 않을 때") {
        then("권한과 경로 오류를 반환하고 원래 글을 유지한다") {
            val leader = fixture.user(3)
            val author = fixture.user(4)
            val pending = fixture.user(5, approved = false)
            val withdrawn = fixture.user(6)
            val gathering = fixture.gathering(leader, author)
            val other = fixture.gathering(leader, author)
            val post = fixture.post(gathering, author)
            val authorAuth = fixture.authorization(author)
            val withdrawnAuth = fixture.authorization(withdrawn)
            jdbc.update(
                "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                now, withdrawn,
            )

            mvc.perform(delete(POST_PATH, gathering, post)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.deletePost(gathering, post, withdrawnAuth)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.deletePost(gathering, post, fixture.authorization(pending)))
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(fixture.deletePost(gathering, post, fixture.authorization(leader)))
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("GATHERING_POST_DELETE_FORBIDDEN"))
            mvc.perform(fixture.deletePost(other, post, authorAuth))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            mvc.perform(fixture.deletePost(gathering, 0, authorAuth))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            jdbc.update("DELETE FROM gathering_members WHERE gathering_id = ? AND user_id = ?", gathering, author)
            mvc.perform(fixture.deletePost(gathering, post, authorAuth))
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("GATHERING_POST_DELETE_FORBIDDEN"))
            fixture.deletedAt(post) shouldBe null
        }
    }

    given("COM-03 소모임이 조기 종료 또는 14주 활동 종료 시각에 도달했을 때") {
        then("종료 정각부터 본인 글 삭제를 거절한다") {
            val leader = fixture.user(7)
            val member = fixture.user(8)
            val auth = fixture.authorization(leader)
            val early = fixture.gathering(leader, member, endedAt = now)
            // 1주차가 9월 14일 월요일에 시작하므로 14주차 다음 월요일 0시 KST에 닫힌다.
            val natural = fixture.gathering(leader, member, closesAt = OffsetDateTime.parse("2026-09-14T03:00:00Z"))
            for (gathering in listOf(early, natural)) {
                val post = fixture.post(gathering, leader, createdAt = OffsetDateTime.parse("2026-12-20T13:00:00Z"))
                mvc.perform(fixture.deletePost(gathering, post, auth))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("GATHERING_POST_DELETE_CLOSED"))
                fixture.deletedAt(post) shouldBe null
            }
        }
    }

    given("생성한 OpenAPI에서 인증 글 삭제 계약을 읽을 때") {
        then("Bearer 인증과 경로 변수 및 본문 없는 204 응답을 반환한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val operation = JsonMapper.builder().build().readTree(response.contentAsString)
                .path("paths").path(POST_PATH).path("delete")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "postId")
            operation.has("requestBody") shouldBe false
            operation.path("responses").path("204").path("content").isEmpty shouldBe true
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe
                setOf("204", "400", "401", "403", "404", "409", "503")
        }
    }
})

private class PostDeleteFixture(
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val now: OffsetDateTime,
) {
    fun user(number: Int, approved: Boolean = true): Long {
        val user = users.create("삭제 테스트 사용자 $number", "+82105570500$number",
            OidcIdentity(OidcProvider.GOOGLE, "gathering-delete-$number", null))
        if (approved) {
            jdbc.update(
                "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
                now, user.id,
            )
        }
        return user.id
    }

    fun gathering(
        leader: Long,
        member: Long,
        closesAt: OffsetDateTime = now.minusDays(4),
        endedAt: OffsetDateTime? = null,
    ): Long {
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                    created_at, recruitment_closes_at, activity_ended_at)
            VALUES (?, '책 모임', '매주 한 권', 'gathering/cover', 3, ?, ?, ?) RETURNING id
            """.trimIndent(), Long::class.java, leader, closesAt.minusDays(1), closesAt, endedAt,
        ))
        jdbc.update(
            "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
            id, leader, member, closesAt.minusHours(1),
        )
        return id
    }

    fun post(gatheringId: Long, author: Long, createdAt: OffsetDateTime = now.minusHours(1)): Long =
        checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, photo_references)
            VALUES (?, ?, 1, ?, ARRAY['photo/1']) RETURNING id
            """.trimIndent(), Long::class.java, gatheringId, author, createdAt,
        ))

    fun deletedAt(postId: Long): OffsetDateTime? = jdbc.queryForObject(
        "SELECT deleted_at FROM gathering_activity_posts WHERE id = ?", OffsetDateTime::class.java, postId,
    )

    fun authorization(userId: Long) = "Bearer ${sessions.issue(userId, now.toInstant()).accessToken}"

    fun deletePost(gatheringId: Long, postId: Long, authorization: String) =
        delete(POST_PATH, gatheringId, postId).header(HttpHeaders.AUTHORIZATION, authorization)
}

@TestConfiguration(proxyBeanMethods = false)
internal class GatheringPostDeleteClockConfiguration {
    @Bean
    @Primary
    fun gatheringPostDeleteClock(): Clock = Clock.fixed(Instant.parse("2026-12-20T15:00:00Z"), ZoneOffset.UTC)

    @Bean
    @Primary
    fun gatheringPostDeletePhotoReader() = GatheringPhotoReadPort { "https://photos.test/$it" }
}
