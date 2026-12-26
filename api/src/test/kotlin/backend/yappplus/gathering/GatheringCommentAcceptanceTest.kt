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
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset

private const val COMMENTS_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/comments"

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, GatheringActivityClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class GatheringCommentAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    users: UserPort,
    sessions: SessionPort,
    clock: Clock,
) : BehaviorSpec({
    val now = clock.instant()
    val timestamp = now.atOffset(ZoneOffset.UTC)
    val mapper = JsonMapper.builder().build()
    fun user(number: Int, approved: Boolean = true): Long {
        val user = users.create("댓글 사용자 $number", "+8210557050${number.toString().padStart(2, '0')}",
            OidcIdentity(OidcProvider.GOOGLE, "gathering-comments-$number", null))
        if (approved) {
            jdbc.update(
                "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
                timestamp, user.id,
            )
        }
        return user.id
    }
    fun gathering(leader: Long, member: Long): Long {
        val closesAt = timestamp.minusDays(2)
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity, created_at, recruitment_closes_at)
            VALUES (?, '댓글 테스트', '활동 인증', 'gathering/cover', 3, ?, ?) RETURNING id
            """.trimIndent(), Long::class.java, leader, closesAt.minusDays(1), closesAt,
        ))
        jdbc.update("INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
            id, leader, member, closesAt.minusHours(1))
        return id
    }
    fun post(gathering: Long, author: Long): Long = checkNotNull(jdbc.queryForObject(
        """
        INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, photo_references)
        VALUES (?, ?, 1, ?, ARRAY['photo/1']) RETURNING id
        """.trimIndent(), Long::class.java, gathering, author, timestamp.minusDays(1),
    ))
    fun comment(post: Long, author: Long, at: OffsetDateTime = timestamp.minusHours(1)): Long =
        checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at)
            VALUES (?, ?, '보존할 댓글', ?) RETURNING id
            """.trimIndent(), Long::class.java, post, author, at,
        ))
    fun request(gathering: Long, post: Long, viewer: Long) =
        get(COMMENTS_PATH, gathering, post)
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(viewer, now).accessToken}")
    fun deleteComment(id: Long) {
        jdbc.update("UPDATE gathering_activity_post_comments SET deleted_at=? WHERE id=?", timestamp, id)
    }

    fun createRequest(gathering: Long, postId: Long, token: String, json: String) =
        post(COMMENTS_PATH, gathering, postId)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json)

    given("COM-03·MEM-05에 따라 승인된 비멤버가 활동 중인 글에 댓글을 작성할 때") {
        then("200자 본문을 두 번 저장하고 목록과 인증 글 집계에 모두 반영한다") {
            val leader = user(11)
            val group = gathering(leader, user(12))
            val viewer = user(13)
            val entry = post(group, leader)
            deleteComment(comment(entry, leader))
            val token = sessions.issue(viewer, now).accessToken
            val body = "👩🏽‍💻".repeat(200)
            val json = mapper.writeValueAsString(mapOf("body" to body, "authorId" to leader))

            val created = (1..2).map { count ->
                val response = mvc.perform(createRequest(group, entry, token, json)).andExpect(status().isCreated)
                    .andExpect(jsonPath("$.commentCount").value(count))
                    .andExpect(jsonPath("$.comment.authorId").value(viewer))
                    .andExpect(jsonPath("$.comment.authorName").value("댓글 사용자 13"))
                    .andExpect(jsonPath("$.comment.body").value(body))
                    .andExpect(jsonPath("$.comment.createdAt").value(now.toString()))
                    .andExpect(jsonPath("$.comment.edited").value(false))
                    .andExpect(jsonPath("$.comment.canEdit").value(true))
                    .andExpect(jsonPath("$.comment.canDelete").value(true))
                    .andReturn().response
                mapper.readTree(response.contentAsString).path("comment").also {
                    it.path("authorProfileImageUrl").isNull shouldBe true
                    it.path("editedAt").isNull shouldBe true
                }
            }
            (created[0].path("id").asLong() < created[1].path("id").asLong()) shouldBe true
            val listing = mvc.perform(request(group, entry, viewer)).andExpect(status().isOk).andReturn().response
            mapper.readTree(listing.contentAsString).path("items").toList() shouldBe created.reversed()
            mvc.perform(get("/api/gatherings/{gatheringId}/activity", group).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].commentCount").value(2))
            mvc.perform(get("/api/gatherings/{gatheringId}/posts/{postId}", group, entry).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.commentCount").value(2))
        }
    }

    given("댓글 본문, 작성 권한 또는 상위 글 상태가 작성 조건을 충족하지 않을 때") {
        then("각 오류를 반환하고 거절된 댓글을 저장하지 않는다") {
            val leader = user(14)
            val member = user(15)
            val group = gathering(leader, member)
            val otherGroup = gathering(member, leader)
            val entry = post(group, leader)
            val future = post(group, leader)
            jdbc.update("UPDATE gathering_activity_posts SET activity_week=14 WHERE id=?", future)
            val viewer = user(16)
            val token = sessions.issue(viewer, now).accessToken
            val pendingToken = sessions.issue(user(17, approved = false), now).accessToken
            val withdrawn = user(18)
            val withdrawnToken = sessions.issue(withdrawn, now).accessToken
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                timestamp, withdrawn)
            val valid = """{"body":"댓글"}"""
            val invalidBodies = listOf("{}", """{"body":42}""", """{"body":null}""", """{"body":"　 "}""",
                mapper.writeValueAsString(mapOf("body" to "👩🏽‍💻".repeat(201))))
            for (json in invalidBodies) {
                mvc.perform(createRequest(group, entry, token, json)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
            mvc.perform(createRequest(group, entry, withdrawnToken, valid)).andExpect(status().isUnauthorized)
            mvc.perform(createRequest(group, entry, pendingToken, valid)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(createRequest(otherGroup, entry, token, valid)).andExpect(status().isNotFound)
            mvc.perform(createRequest(group, future, token, valid)).andExpect(status().isNotFound)

            jdbc.update("UPDATE gatherings SET activity_ended_at=? WHERE id=?", timestamp.plusNanos(1_000), group)
            mvc.perform(createRequest(group, entry, token, valid)).andExpect(status().isCreated)
            jdbc.update("UPDATE gatherings SET activity_ended_at=? WHERE id=?", timestamp, group)
            mvc.perform(createRequest(group, entry, token, valid)).andExpect(status().isCreated)
                .andExpect(jsonPath("$.comment.canEdit").value(false))
                .andExpect(jsonPath("$.comment.canDelete").value(true))
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?", timestamp, entry)
            mvc.perform(createRequest(group, entry, token, valid)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            jdbc.queryForObject(
                "SELECT count(*) FROM gathering_activity_post_comments WHERE post_id IN (?, ?)",
                Long::class.java, entry, future,
            ) shouldBe 2L
        }
    }

    given("COM-03·MEM-05에 따라 활동 인증 글의 댓글을 조회할 때") {
        then("승인 비멤버도 빈 목록을 읽고 삭제·불일치 글과 미승인 요청은 거절된다") {
            val leader = user(1)
            val member = user(2)
            val viewer = user(3)
            val pending = user(4, approved = false)
            val group = gathering(leader, member)
            val otherGroup = gathering(member, leader)
            val entry = post(group, leader)

            mvc.perform(get(COMMENTS_PATH, group, entry)).andExpect(status().isUnauthorized)
            mvc.perform(request(group, entry, pending)).andExpect(status().isForbidden)
            val empty = mvc.perform(request(group, entry, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(0)).andReturn().response
            mapper.readTree(empty.contentAsString).path("nextCursor").isNull shouldBe true
            mvc.perform(request(otherGroup, entry, viewer)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            mvc.perform(request(group, 0, viewer)).andExpect(status().isBadRequest)
            mvc.perform(request(group, entry, viewer).param("cursor", "invalid")).andExpect(status().isBadRequest)

            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?", timestamp, entry)
            mvc.perform(request(group, entry, viewer)).andExpect(status().isNotFound)
        }
    }

    given("동일 시각 댓글이 여러 페이지에 걸쳐 있고 페이지 사이에 댓글이 추가·삭제될 때") {
        then("기존 커서로 중복 없이 이어 읽고 다른 글에서 사용한 커서는 거절한다") {
            val leader = user(5)
            val member = user(6)
            val group = gathering(leader, member)
            val entry = post(group, leader)
            val otherPost = post(group, leader)
            val ids = List(23) { comment(entry, member) }

            val first = mapper.readTree(mvc.perform(request(group, entry, member))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            first.path("items").map { it.path("id").asLong() } shouldBe ids.asReversed().take(20)
            val cursor = first.path("nextCursor").asText()
            mvc.perform(request(group, otherPost, member).param("cursor", cursor)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))

            deleteComment(ids[3])
            deleteComment(ids[1])
            comment(entry, leader, timestamp)

            val next = mapper.readTree(mvc.perform(request(group, entry, member).param("cursor", cursor))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            next.path("items").map { it.path("id").asLong() } shouldBe listOf(ids[2], ids[0])
            next.path("nextCursor").isNull shouldBe true
        }
    }

    given("활동 중인 글에 본인·타인·탈퇴 작성자의 댓글이 남아 있을 때") {
        then("작성자별 권한과 탈퇴 표시를 반환하며 종료 후에도 유효 댓글을 읽을 수 있다") {
            val leader = user(7)
            val member = user(8)
            val viewer = user(9)
            val former = user(10)
            val group = gathering(leader, member)
            val entry = post(group, leader)
            comment(entry, leader)
            comment(entry, former)
            comment(entry, viewer)
            deleteComment(comment(entry, member))
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                timestamp, former)

            mvc.perform(request(group, entry, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].canEdit").value(true))
                .andExpect(jsonPath("$.items[0].canDelete").value(true))
                .andExpect(jsonPath("$.items[2].canEdit").value(false))
                .andExpect(jsonPath("$.items[2].canDelete").value(false))
                .andExpect(jsonPath("$.items[1].authorId").hasJsonPath())
                .andExpect(jsonPath("$.items[1].authorProfileImageUrl").hasJsonPath())
                .andExpect(jsonPath("$.items[1].authorName").value("탈퇴 사용자"))
                .andExpect(jsonPath("$.items[1].body").value("보존할 댓글"))
                .andExpect(jsonPath("$.items[1].canEdit").value(false))
                .andReturn().response.contentAsString.let(mapper::readTree).path("items")[1].let {
                    it.path("authorId").isNull shouldBe true
                    it.path("authorProfileImageUrl").isNull shouldBe true
                }

            jdbc.update("UPDATE gatherings SET activity_ended_at=? WHERE id=?", timestamp, group)
            val token = sessions.issue(viewer, now).accessToken
            val detail = mapper.readTree(mvc.perform(get("/api/gatherings/{gatheringId}/posts/{postId}", group, entry)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val comments = mapper.readTree(mvc.perform(request(group, entry, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].canEdit").value(false))
                .andExpect(jsonPath("$.items[0].canDelete").value(true))
                .andReturn().response.contentAsString)
            detail.path("commentCount").asInt() shouldBe comments.path("items").size()
        }
    }

    given("생성된 댓글 목록 OpenAPI 계약을 확인할 때") {
        then("Bearer 인증, 경로 ID, 커서와 오류 상태를 제공한다") {
            val document = mapper.readTree(mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val detail = document.path("paths").path("/api/gatherings/{gatheringId}/posts/{postId}").path("get")
            detail.path("responses").has("200") shouldBe true
            val operation = document.path("paths").path(COMMENTS_PATH).path("get")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "postId", "cursor")
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe setOf("200", "400", "401", "403", "404", "503")
            document.at("/components/schemas/GatheringCommentPageResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("items", "nextCursor")
            document.at("/components/schemas/GatheringCommentResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("id", "authorId", "authorName", "authorProfileImageUrl", "body", "createdAt", "edited", "editedAt", "canEdit", "canDelete")
            document.at("/components/schemas/GatheringCommentResponse/properties/createdAt/format").asText() shouldBe "date-time"
        }
    }

    given("생성된 댓글 작성 OpenAPI 계약을 확인할 때") {
        then("Bearer 인증, 필수 본문, 작성 결과와 오류 상태를 제공한다") {
            val document = mapper.readTree(mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val operation = document.path("paths").path(COMMENTS_PATH).path("post")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("requestBody").path("required").asBoolean() shouldBe true
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe
                setOf("201", "400", "401", "403", "404", "415", "503")
            document.at("/components/schemas/GatheringCommentCreateRequest/required").map { it.asText() } shouldBe listOf("body")
            document.at("/components/schemas/GatheringCommentCreateResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("comment", "commentCount")
        }
    }
})
