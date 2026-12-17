package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val ACTIVITY_NOW = Instant.parse("2026-12-23T03:00:00Z")
private val ACTIVITY_CLOSE = OffsetDateTime.parse("2026-12-19T06:00:00Z")
private const val ACTIVITY_PATH = "/api/gatherings/{gatheringId}/activity"
private const val LIKE_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/likes/me"

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, GatheringActivityClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
internal class GatheringActivityAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    users: UserPort,
    sessions: SessionPort,
) : BehaviorSpec({
    val fixture = ActivityFixture(jdbc, users, sessions)
    val mapper = JsonMapper.builder().build()

    given("COM-03 활동 인증 탭을 승인된 사용자와 미승인 사용자가 조회할 때") {
        then("비멤버도 읽을 수 있고 활동 중 참가자만 작성할 수 있다") {
            val leader = fixture.user(1)
            val member = fixture.user(2)
            val nonMember = fixture.user(3)
            val pending = fixture.user(4, approved = false)
            val gathering = fixture.gathering(leader, member)
            val url = get(ACTIVITY_PATH, gathering)

            mvc.perform(url).andExpect(status().isUnauthorized)
            mvc.perform(fixture.request(gathering, pending)).andExpect(status().isForbidden)
            mvc.perform(fixture.request(gathering, leader)).andExpect(status().isOk)
                .andExpect(jsonPath("$.canWrite").value(true))
            mvc.perform(fixture.request(gathering, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.canWrite").value(true))
            val authenticatedRequest = fixture.request(gathering, nonMember)
            val empty = mvc.perform(authenticatedRequest).andExpect(status().isOk)
                .andExpect(jsonPath("$.canWrite").value(false))
                .andExpect(jsonPath("$.weeks.length()").value(2))
                .andExpect(jsonPath("$.weeks[0].completed").value(false))
                .andExpect(jsonPath("$.items.length()").value(0))
                .andReturn().response
            mapper.readTree(empty.contentAsString).path("nextCursor").isNull shouldBe true

            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                ACTIVITY_NOW.atOffset(ZoneOffset.UTC), nonMember)
            mvc.perform(authenticatedRequest).andExpect(status().isUnauthorized)
        }
    }

    given("소모임이 모집 중이거나 반려 또는 종료되었을 때") {
        then("미시작과 삭제는 각각 조회 오류이고 월요일 0시 조기 종료 모임은 1주차까지 읽기 전용이다") {
            val leader = fixture.user(5)
            val member = fixture.user(6)
            val recruiting = fixture.gathering(leader, closesAt = ACTIVITY_NOW.atOffset(ZoneOffset.UTC).plusHours(1))
            val rejected = fixture.gathering(leader)
            for (gathering in listOf(recruiting, rejected)) {
                mvc.perform(fixture.request(gathering, leader)).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("GATHERING_ACTIVITY_NOT_STARTED"))
            }
            val deleted = fixture.gathering(leader, member)
            jdbc.update("UPDATE gatherings SET deleted_at=? WHERE id=?", ACTIVITY_NOW.atOffset(ZoneOffset.UTC), deleted)
            mvc.perform(fixture.request(deleted, leader)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))

            val ended = fixture.gathering(leader, member, endedAt = OffsetDateTime.parse("2026-12-20T15:00:00Z"))
            mvc.perform(fixture.request(ended, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks.length()").value(1))
                .andExpect(jsonPath("$.canWrite").value(false))
        }
    }

    given("같은 주차·작성 시각의 글이 21개이고 지난 주차에도 뒤늦게 올린 글이 있을 때") {
        then("ID로 페이지를 이어 읽고 삭제된 글·댓글을 제외하며 마지막 글 삭제 시 미인증으로 돌린다") {
            val leader = fixture.user(7)
            val member = fixture.user(8)
            val viewer = fixture.user(9)
            val gathering = fixture.gathering(leader, member)
            val weekTwo = List(21) { fixture.post(gathering, leader, week = 2) }
            val weekOne = fixture.post(gathering, member, week = 1, createdAt = ACTIVITY_NOW.atOffset(ZoneOffset.UTC))
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?), (?, ?)",
                weekTwo.last(), leader, weekTwo.last(), viewer)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)
            jdbc.update(
                """
                INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at, deleted_at)
                VALUES (?, ?, '댓글', ?, NULL), (?, ?, '삭제된 댓글', ?, ?)
                """.trimIndent(), weekTwo.last(), leader, now, weekTwo.last(), member, now, now,
            )

            val first = mvc.perform(fixture.request(gathering, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(true))
                .andExpect(jsonPath("$.weeks[1].completed").value(true))
                .andExpect(jsonPath("$.items[0].likeCount").value(2))
                .andExpect(jsonPath("$.items[0].likedByMe").value(true))
                .andExpect(jsonPath("$.items[0].commentCount").value(1))
                .andExpect(jsonPath("$.items[0].photoPreviewReferences.length()").value(3))
                .andExpect(jsonPath("$.items[0].photoCount").value(4))
                .andExpect(jsonPath("$.items[0].authorId").value(leader))
                .andReturn().response
            val firstPage = mapper.readTree(first.contentAsString)
            firstPage.path("items").map { it.path("id").asLong() } shouldBe weekTwo.asReversed().take(20)
            firstPage.path("items").first().path("body").isNull shouldBe true
            val cursor = firstPage.path("nextCursor").asText()
            mvc.perform(fixture.request(gathering, leader).param("cursor", cursor)).andExpect(status().isBadRequest)
            mvc.perform(fixture.request(gathering, viewer).param("cursor", "invalid")).andExpect(status().isBadRequest)
            val second = mvc.perform(fixture.request(gathering, viewer).param("cursor", cursor))
                .andExpect(status().isOk).andReturn().response
            val secondPage = mapper.readTree(second.contentAsString)
            secondPage.path("items").map { it.path("id").asLong() } shouldBe listOf(weekTwo.first(), weekOne)
            secondPage.path("nextCursor").isNull shouldBe true

            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?", now, weekOne)
            mvc.perform(fixture.request(gathering, viewer).param("cursor", cursor))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(false))
                .andExpect(jsonPath("$.weeks[1].completed").value(true))
                .andExpect(jsonPath("$.items.length()").value(1))
        }
    }

    given("COM-03·MEM-05 활동 중인 인증 글에 승인된 비멤버가 반응할 때") {
        then("동시 추가와 취소 재시도는 본인 좋아요 한 건만 변경하고 목록 집계에도 반영한다") {
            val leader = fixture.user(10)
            val member = fixture.user(11)
            val viewer = fixture.user(12)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 1)
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", post, leader)

            val requests = List(4) { put(LIKE_PATH, gathering, post).header(HttpHeaders.AUTHORIZATION, fixture.bearer(viewer)) }
            val executor = Executors.newFixedThreadPool(requests.size)
            try {
                val responses = requests.map { request ->
                    executor.submit {
                        mvc.perform(request).andExpect(status().isOk)
                            .andExpect(jsonPath("$.likedByMe").value(true))
                            .andExpect(jsonPath("$.likeCount").value(2))
                    }
                }
                responses.forEach { it.get(20, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }
            mvc.perform(fixture.request(gathering, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].likedByMe").value(true))
                .andExpect(jsonPath("$.items[0].likeCount").value(2))

            repeat(2) {
                mvc.perform(delete(LIKE_PATH, gathering, post).header(HttpHeaders.AUTHORIZATION, fixture.bearer(viewer)))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.likedByMe").value(false))
                    .andExpect(jsonPath("$.likeCount").value(1))
            }
            mvc.perform(fixture.request(gathering, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].likedByMe").value(false))
                .andExpect(jsonPath("$.items[0].likeCount").value(1))
        }
    }

    given("좋아요 요청이 읽기 전용 모임이나 열람할 수 없는 글에 도착할 때") {
        then("글의 소속과 상태를 검증하고 미승인·탈퇴 계정의 요청을 거절한다") {
            val leader = fixture.user(13)
            val member = fixture.user(14)
            val viewer = fixture.user(15)
            val pending = fixture.user(16, approved = false)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 1)
            val otherGathering = fixture.gathering(member, leader)
            val deletedPost = fixture.post(gathering, leader, week = 1)
            val futurePost = fixture.post(gathering, leader, week = 3)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?", now, deletedPost)

            mvc.perform(put(LIKE_PATH, gathering, post)).andExpect(status().isUnauthorized)
            mvc.perform(put(LIKE_PATH, gathering, post).header(HttpHeaders.AUTHORIZATION, fixture.bearer(pending)))
                .andExpect(status().isForbidden)
            val auth = fixture.bearer(viewer)
            mvc.perform(put(LIKE_PATH, gathering, 0).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest)
            for ((parent, target) in listOf(otherGathering to post, gathering to deletedPost, gathering to futurePost)) {
                mvc.perform(put(LIKE_PATH, parent, target).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
            }

            val ended = fixture.gathering(leader, member, endedAt = now)
            val naturallyEnded = fixture.gathering(leader, member, closesAt = now.minusWeeks(15))
            val recruiting = fixture.gathering(leader, closesAt = now.plusHours(1))
            val rejected = fixture.gathering(leader)
            for (inactive in listOf(ended, naturallyEnded, recruiting, rejected)) {
                val inactivePost = fixture.post(inactive, leader, week = 1)
                mvc.perform(put(LIKE_PATH, inactive, inactivePost).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("GATHERING_POST_LIKES_CLOSED"))
                mvc.perform(delete(LIKE_PATH, inactive, inactivePost).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isConflict)
            }

            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, viewer)
            mvc.perform(put(LIKE_PATH, gathering, post).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isUnauthorized)
        }
    }

    given("OpenAPI에서 앱 활동 인증 조회 계약을 확인할 때") {
        then("Bearer 인증·경로 ID·커서·성공 및 상태별 오류를 문서화한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val doc = mapper.readTree(response.contentAsString)
            for (method in listOf("put", "delete")) {
                val likeOperation = doc.path("paths").path(LIKE_PATH).path(method)
                likeOperation.path("security").any { it.has("userBearerAuth") } shouldBe true
                likeOperation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "postId")
                likeOperation.path("responses").fieldNames().asSequence().toSet()
                    .containsAll(setOf("200", "400", "401", "403", "404", "409", "503")) shouldBe true
            }
            doc.at("/components/schemas/GatheringPostLikeResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("likedByMe", "likeCount")
            val operation = doc.path("paths").path(ACTIVITY_PATH).path("get")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "cursor")
            operation.path("responses").fieldNames().asSequence().toSet()
                .containsAll(setOf("200", "400", "401", "403", "404", "409", "503")) shouldBe true
            doc.at("/components/schemas/GatheringActivityResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("weeks", "canWrite", "items", "nextCursor")
            doc.at("/components/schemas/GatheringActivityPostResponse/properties/createdAt/format").asText() shouldBe "date-time"
        }
    }
})

private class ActivityFixture(private val jdbc: JdbcTemplate, private val users: UserPort, private val sessions: SessionPort) {
    fun user(number: Int, approved: Boolean = true): Long {
        val user = users.create("인증 사용자 $number", "+8210557040${number.toString().padStart(2, '0')}",
            OidcIdentity(OidcProvider.GOOGLE, "gathering-activity-$number", null))
        if (approved) {
            jdbc.update(
                "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
                ACTIVITY_NOW.atOffset(ZoneOffset.UTC), user.id,
            )
        }
        return user.id
    }

    fun gathering(
        leader: Long,
        member: Long? = null,
        closesAt: OffsetDateTime = ACTIVITY_CLOSE,
        endedAt: OffsetDateTime? = null,
    ): Long {
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                    created_at, recruitment_closes_at, activity_ended_at)
            VALUES (?, '책 모임', '매주 한 권', 'gathering/cover', 3, ?, ?, ?) RETURNING id
            """.trimIndent(), Long::class.java, leader, closesAt.minusDays(1), closesAt, endedAt,
        ))
        if (member != null) {
            jdbc.update("INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                id, leader, member, closesAt.minusHours(1))
        }
        return id
    }

    fun post(gathering: Long, author: Long, week: Int, createdAt: OffsetDateTime = ACTIVITY_NOW.atOffset(ZoneOffset.UTC).minusHours(1)): Long =
        checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, photo_references)
            VALUES (?, ?, ?, ?, ARRAY['photo/1', 'photo/2', 'photo/3', 'photo/4']) RETURNING id
            """.trimIndent(), Long::class.java, gathering, author, week, createdAt,
        ))

    fun request(gathering: Long, user: Long) = get(ACTIVITY_PATH, gathering)
        .header(HttpHeaders.AUTHORIZATION, bearer(user))

    fun bearer(user: Long): String = "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}"
}

@TestConfiguration(proxyBeanMethods = false)
internal class GatheringActivityClockConfiguration {
    @Bean
    @Primary
    fun gatheringActivityClock(): Clock = Clock.fixed(ACTIVITY_NOW, ZoneOffset.UTC)
}
