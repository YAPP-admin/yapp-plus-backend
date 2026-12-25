package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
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
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val ACTIVITY_NOW = Instant.parse("2026-12-23T03:00:00Z")
private val ACTIVITY_CLOSE = OffsetDateTime.parse("2026-12-19T06:00:00Z")
private const val DETAIL_PATH = "/api/gatherings/{gatheringId}/posts/{postId}"
private const val CREATE_PATH = "/api/gatherings/{gatheringId}/posts"
private const val CREATE_RESERVATION_PATH = "/api/gatherings/{gatheringId}/post-photo-uploads"
private const val RESERVATION_PATH = "$DETAIL_PATH/photo-uploads"
private const val LIKE_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/likes/me"
private const val COMMENT_DELETE_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}"
private const val ACTIVITY_PATH = "/api/gatherings/{gatheringId}/activity"
private const val COMMENT_EDIT_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}"
private const val COMMENT_LIST_PATH = "/api/gatherings/{gatheringId}/posts/{postId}/comments"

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
    photos: RecordingGatheringPhotos,
) : BehaviorSpec({
    val fixture = ActivityFixture(jdbc, users, sessions)
    val mapper = JsonMapper.builder().build()

    given("COM-03 활동 인증 탭을 승인된 사용자와 미승인 사용자가 조회할 때") {
        then("승인된 비멤버도 사진을 읽을 수 있고 활동 중 참가자만 작성할 수 있다") {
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

            fixture.post(gathering, leader, week = 1)
            val before = photos.issued.get()
            mvc.perform(get(ACTIVITY_PATH, gathering)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.request(gathering, pending)).andExpect(status().isForbidden)
            photos.issued.get() shouldBe before

            repeat(2) {
                mvc.perform(fixture.request(gathering, nonMember)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].photoPreviewUrls.length()").value(3))
            }
            photos.issued.get() shouldBe before + 6

            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                ACTIVITY_NOW.atOffset(ZoneOffset.UTC), nonMember)
            mvc.perform(authenticatedRequest).andExpect(status().isUnauthorized)
            photos.issued.get() shouldBe before + 6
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

            val before = photos.issued.get()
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
            val firstPost = firstPage.path("items").first()
            firstPost.path("body").isNull shouldBe true
            firstPost.path("photoPreviewReferences").map { it.asText() } shouldBe listOf("photo/1", "photo/2", "photo/3")
            firstPost.path("photoPreviewUrls").map { it.asText() } shouldBe
                listOf("https://photos.test/photo/1", "https://photos.test/photo/2", "https://photos.test/photo/3")
            photos.issued.get() shouldBe before + 20 * 3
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

    given("COM-03·MEM-04·MEM-05 종료된 모임의 탈퇴 작성자가 남긴 인증 글이 있을 때") {
        then("승인된 비멤버가 순서대로 모든 사진과 목록과 동일한 집계를 받는다") {
            val leader = fixture.user(10)
            val member = fixture.user(11)
            val viewer = fixture.user(12)
            val ended = ACTIVITY_NOW.atOffset(ZoneOffset.UTC).minusMinutes(15)
            val gathering = fixture.gathering(leader, member, endedAt = ended)
            val post = fixture.post(gathering, leader, week = 2)
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", post, viewer)
            jdbc.update(
                """
                INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at, deleted_at)
                VALUES (?, ?, '보존 댓글', ?, NULL), (?, ?, '삭제 댓글', ?, ?)
                """.trimIndent(), post, leader, ended, post, member, ended, ended,
            )
            jdbc.update(
                "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                ended, leader,
            )
            val listing = mvc.perform(fixture.request(gathering, viewer)).andExpect(status().isOk).andReturn().response
            val detail = mvc.perform(fixture.detail(gathering, post, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.authorName").value("탈퇴 사용자"))
                .andExpect(jsonPath("$.id").value(post))
                .andExpect(jsonPath("$.photoUrls[0]").value("https://photos.test/photo/1"))
                .andExpect(jsonPath("$.photoUrls[3]").value("https://photos.test/photo/4"))
                .andExpect(jsonPath("$.photoUrls.length()").value(4))
                .andExpect(jsonPath("$.commentCount").value(1))
                .andReturn().response
            val listedPost = mapper.readTree(listing.contentAsString).path("items").first()
            val detailedPost = mapper.readTree(detail.contentAsString)
            listOf("likeCount", "likedByMe", "commentCount").forEach { field ->
                detailedPost.path(field) shouldBe listedPost.path(field)
            }
            detailedPost.path("authorId").isNull shouldBe true
            detailedPost.path("authorProfileImageUrl").isNull shouldBe true
            detailedPost.has("comments") shouldBe false
        }
    }

    given("인증 글이 없거나 다른 모임 소속이거나 열람 권한이 없을 때") {
        then("오류 응답을 반환하고 사진 읽기 URL을 발급하지 않는다") {
            val leader = fixture.user(13)
            val member = fixture.user(14)
            val viewer = fixture.user(15)
            val pending = fixture.user(16, approved = false)
            val withdrawn = fixture.user(17)
            val gathering = fixture.gathering(leader, member)
            val other = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 1)
            mvc.perform(fixture.detail(gathering, post, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.authorId").value(leader))
                .andExpect(jsonPath("$.authorName").value("인증 사용자 13"))
                .andExpect(jsonPath("$.likedByMe").value(false))
            val withdrawnRequest = fixture.detail(gathering, post, withdrawn)
            jdbc.update(
                "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                ACTIVITY_NOW.atOffset(ZoneOffset.UTC), withdrawn,
            )
            val before = photos.issued.get()
            mvc.perform(withdrawnRequest).andExpect(status().isUnauthorized)

            mvc.perform(get(DETAIL_PATH, gathering, post)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.detail(gathering, post, pending)).andExpect(status().isForbidden)
            mvc.perform(fixture.detail(gathering, 0, viewer)).andExpect(status().isBadRequest)
            mvc.perform(fixture.detail(other, post, viewer)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_NOT_FOUND"))
            mvc.perform(fixture.detail(gathering, Long.MAX_VALUE, viewer)).andExpect(status().isNotFound)
            jdbc.update(
                "UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?",
                ACTIVITY_NOW.atOffset(ZoneOffset.UTC), post,
            )
            mvc.perform(fixture.detail(gathering, post, viewer)).andExpect(status().isNotFound)
            val remaining = fixture.post(gathering, leader, week = 1)
            jdbc.update("UPDATE gatherings SET deleted_at=? WHERE id=?", ACTIVITY_NOW.atOffset(ZoneOffset.UTC), gathering)
            mvc.perform(fixture.detail(gathering, remaining, viewer)).andExpect(status().isNotFound)
            photos.issued.get() shouldBe before
        }
    }

    given("COM-03·MEM-05 현재 참여 중인 작성자가 첫 주의 마지막 인증 글을 수정할 때") {
        then("새 사진과 재정렬한 기존 사진을 반영하고 댓글과 좋아요를 보존한다") {
            val leader = fixture.user(60)
            val member = fixture.user(61)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, member, week = 1)
            val createdAt = ACTIVITY_NOW.atOffset(ZoneOffset.UTC).minusHours(1)
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", post, leader)
            jdbc.update(
                "INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at) VALUES (?, ?, ?, ?)",
                post, leader, "보존 댓글", createdAt,
            )

            val upload = mvc.perform(fixture.reserve(gathering, post, member)).andExpect(status().isCreated)
                .andExpect(jsonPath("$.uploadHeaders['If-None-Match']").value("*"))
                .andReturn().response
            val reference = mapper.readTree(upload.contentAsString).path("reference").asText()
            val body = "👩‍💻".repeat(500)
            val finalReferences = listOf("photo/4", reference, "photo/1")
            val update = mapper.writeValueAsString(mapOf("weekNumber" to 2, "body" to body, "photoReferences" to finalReferences))
            mvc.perform(fixture.edit(gathering, post, member, update)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
            mvc.perform(fixture.detail(gathering, post, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.week").value(1))
                .andExpect(jsonPath("$.photoReferences[0]").value("photo/1"))
                .andExpect(jsonPath("$.body").isEmpty)

            photos.completedUploads.add(reference)
            repeat(2) {
                mvc.perform(fixture.edit(gathering, post, member, update)).andExpect(status().isNoContent)
            }
            val edited = mvc.perform(fixture.detail(gathering, post, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.id").value(post))
                .andExpect(jsonPath("$.week").value(2))
                .andExpect(jsonPath("$.authorId").value(member))
                .andExpect(jsonPath("$.createdAt").value(createdAt.toInstant().toString()))
                .andExpect(jsonPath("$.body").value(body))
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.commentCount").value(1))
                .andReturn().response
            mapper.readTree(edited.contentAsString).path("photoReferences").map { it.asText() } shouldBe finalReferences
            mvc.perform(fixture.request(gathering, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(false))
                .andExpect(jsonPath("$.weeks[1].completed").value(true))
                .andExpect(jsonPath("$.items[0].photoPreviewReferences[0]").value("photo/4"))

            val pastWeek = """{"weekNumber":1,"photoReferences":["photo/1"]}"""
            mvc.perform(fixture.edit(gathering, post, member, pastWeek)).andExpect(status().isNoContent)
            mvc.perform(fixture.detail(gathering, post, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.week").value(1))
                .andExpect(jsonPath("$.body").isEmpty)
            mvc.perform(fixture.edit(gathering, post, member, update)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
        }
    }

    given("인증 글 수정 요청의 작성자·참여 상태·주차·사진이 유효하지 않을 때") {
        then("요청을 거절하고 대상 글의 본문과 사진을 보존한다") {
            val leader = fixture.user(62)
            val member = fixture.user(63)
            val pending = fixture.user(64, approved = false)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, member, week = 1)
            val anotherPost = fixture.post(gathering, member, week = 2)
            val valid = """{"weekNumber":1,"body":"수정","photoReferences":["photo/1"]}"""

            mvc.perform(put(DETAIL_PATH, gathering, post).contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isUnauthorized)
            mvc.perform(fixture.edit(gathering, post, leader, valid)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_EDIT_FORBIDDEN"))
            mvc.perform(fixture.edit(gathering, post, pending, valid)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(fixture.edit(gathering, post, member, """{"weekNumber":1,"photoReferences":[]}"""))
                .andExpect(status().isBadRequest)
            mvc.perform(fixture.edit(gathering, post, member, valid.replace("\"weekNumber\":1", "\"weekNumber\":3")))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("GATHERING_POST_FUTURE_WEEK"))

            mvc.perform(fixture.reserve(gathering, anotherPost, member, size = 10_485_761L)).andExpect(status().isBadRequest)
            mvc.perform(fixture.reserve(gathering, anotherPost, member, contentType = "image/gif")).andExpect(status().isBadRequest)
            val otherUpload = mvc.perform(fixture.reserve(gathering, anotherPost, member)).andExpect(status().isCreated)
                .andReturn().response
            val otherRef = mapper.readTree(otherUpload.contentAsString).path("reference").asText()
            photos.completedUploads.add(otherRef)
            mvc.perform(fixture.edit(gathering, anotherPost, member, valid.replace("photo/1", otherRef)))
                .andExpect(status().isNoContent)
            mvc.perform(fixture.edit(gathering, post, member, valid.replace("photo/1", otherRef)))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))

            val ended = ACTIVITY_NOW.atOffset(ZoneOffset.UTC).minusMinutes(1)
            jdbc.update("UPDATE gatherings SET activity_ended_at=? WHERE id=?", ended, gathering)
            mvc.perform(fixture.edit(gathering, post, member, valid)).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_EDIT_CLOSED"))
            jdbc.update("UPDATE gatherings SET activity_ended_at=NULL WHERE id=?", gathering)
            jdbc.update("DELETE FROM gathering_members WHERE gathering_id=? AND user_id=?", gathering, member)
            mvc.perform(fixture.edit(gathering, post, member, valid)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_EDIT_FORBIDDEN"))
            jdbc.queryForObject("SELECT body FROM gathering_activity_posts WHERE id=?", String::class.java, post) shouldBe null
            jdbc.queryForObject("SELECT photo_references[1] FROM gathering_activity_posts WHERE id=?", String::class.java, post) shouldBe "photo/1"
        }
    }

    given("COM-03 댓글을 작성한 승인 비멤버가 화면 기준 200자로 수정할 때") {
        then("최초 작성 시각과 목록 위치·댓글 수를 유지하고 본문과 수정 시각을 반환한다") {
            val leader = fixture.user(50)
            val member = fixture.user(51)
            val author = fixture.user(52)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 2)
            val createdAt = ACTIVITY_NOW.minusSeconds(60)
            val comment = fixture.comment(post, author, createdAt)
            val newer = fixture.comment(post, member, createdAt.plusSeconds(1))
            val newBody = "👩‍👩‍👦e\u0301".repeat(100)
            fun comments() = mapper.readTree(
                mvc.perform(fixture.comments(gathering, post, author))
                    .andExpect(status().isOk).andReturn().response.contentAsString,
            ).path("items")

            val initial = comments()
            initial.map { it.path("id").asLong() } shouldBe listOf(newer, comment)
            initial[1].path("edited").asBoolean() shouldBe false
            initial[1].path("editedAt").isNull shouldBe true
            mvc.perform(fixture.edit(gathering, post, comment, author, mapper.writeValueAsString(mapOf("body" to newBody))))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.id").value(comment))
                .andExpect(jsonPath("$.body").value(newBody))
                .andExpect(jsonPath("$.createdAt").value(createdAt.toString()))
                .andExpect(jsonPath("$.edited").value(true))
                .andExpect(jsonPath("$.editedAt").value(ACTIVITY_NOW.toString()))
            val updated = comments()
            updated.map { it.path("id").asLong() } shouldBe listOf(newer, comment)
            updated[1].path("body").asText() shouldBe newBody
            updated[1].path("createdAt").asText() shouldBe createdAt.toString()
            updated[1].path("edited").asBoolean() shouldBe true
            updated[1].path("editedAt").asText() shouldBe ACTIVITY_NOW.toString()
            jdbc.queryForObject(
                "SELECT author_user_id FROM gathering_activity_post_comments WHERE id = ? AND post_id = ?",
                Long::class.java, comment, post,
            ) shouldBe author
            mvc.perform(fixture.request(gathering, author)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].commentCount").value(2))

            for (invalid in listOf("{}", "{\"body\":null}", "{\"body\":42}", "{\"body\":\"  \"}",
                mapper.writeValueAsString(mapOf("body" to "${newBody}가")))) {
                mvc.perform(fixture.edit(gathering, post, comment, author, invalid))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
            jdbc.queryForObject(
                "SELECT body FROM gathering_activity_post_comments WHERE id = ?", String::class.java, comment,
            ) shouldBe newBody
        }
    }

    given("MEM-05 승인 여부·댓글 소속·삭제 상태가 다른 수정 요청을 보낼 때") {
        then("인증 실패, 권한 거절과 수정 대상 없음으로 응답한다") {
            val leader = fixture.user(53)
            val member = fixture.user(54)
            val author = fixture.user(55)
            val pending = fixture.user(56, approved = false)
            val gathering = fixture.gathering(leader, member)
            val otherGathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 2)
            val otherPost = fixture.post(gathering, leader, week = 2)
            val futurePost = fixture.post(gathering, leader, week = 3)
            val comment = fixture.comment(post, author)
            val deletedComment = fixture.comment(post, author)
            val futureComment = fixture.comment(futurePost, author)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)
            val body = """{"body":"새 댓글"}"""

            mvc.perform(patch(COMMENT_EDIT_PATH, gathering, post, comment)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.edit(gathering, post, comment, pending, body)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(fixture.edit(gathering, post, comment, member, body)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_AUTHOR_REQUIRED"))
            jdbc.update("UPDATE gathering_activity_post_comments SET deleted_at = ? WHERE id = ?", now, deletedComment)
            for (request in listOf(
                fixture.edit(otherGathering, post, comment, author, body),
                fixture.edit(gathering, otherPost, comment, author, body),
                fixture.edit(gathering, post, deletedComment, author, body),
                fixture.edit(gathering, futurePost, futureComment, author, body),
            )) {
                mvc.perform(request).andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_NOT_FOUND"))
            }
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at = ? WHERE id = ?", now, post)
            mvc.perform(fixture.edit(gathering, post, comment, author, body)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_NOT_FOUND"))
            val withdrawnRequest = fixture.edit(gathering, otherPost, comment, author, body)
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, author)
            mvc.perform(withdrawnRequest).andExpect(status().isUnauthorized)
        }
    }

    given("소모임이 종료되었을 때 작성자가 댓글을 수정할 때") {
        then("조기 종료 시각과 14주차 종료 시각부터 읽기 전용이다") {
            val leader = fixture.user(57)
            val member = fixture.user(58)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)
            val early = fixture.gathering(leader, member, endedAt = now)
            val natural = fixture.gathering(leader, member, closesAt = OffsetDateTime.parse("2026-09-19T06:00:00Z"))
            for (gathering in listOf(early, natural)) {
                val post = fixture.post(gathering, leader, week = 1)
                val comment = fixture.comment(post, member)
                mvc.perform(fixture.edit(gathering, post, comment, member, """{"body":"종료 후 요청"}"""))
                    .andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_EDIT_CLOSED"))
            }
        }
    }

    given("COM-03·MEM-05 활동 중인 인증 글에 승인된 비멤버가 반응할 때") {
        then("동시 추가와 취소 재시도는 본인 좋아요 한 건만 변경하고 목록 집계에도 반영한다") {
            val leader = fixture.user(30)
            val member = fixture.user(31)
            val viewer = fixture.user(32)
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

            mvc.perform(fixture.detail(gathering, post, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.likedByMe").value(true))
                .andExpect(jsonPath("$.likeCount").value(2))

            repeat(2) {
                mvc.perform(delete(LIKE_PATH, gathering, post).header(HttpHeaders.AUTHORIZATION, fixture.bearer(viewer)))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.likedByMe").value(false))
                    .andExpect(jsonPath("$.likeCount").value(1))
            }
            mvc.perform(fixture.request(gathering, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].likedByMe").value(false))
                .andExpect(jsonPath("$.items[0].likeCount").value(1))
            mvc.perform(fixture.detail(gathering, post, viewer)).andExpect(status().isOk)
                .andExpect(jsonPath("$.likedByMe").value(false))
                .andExpect(jsonPath("$.likeCount").value(1))
        }
    }

    given("좋아요 요청이 읽기 전용 모임이나 열람할 수 없는 글에 도착할 때") {
        then("글의 소속과 상태를 검증하고 미승인·탈퇴 계정의 요청을 거절한다") {
            val leader = fixture.user(33)
            val member = fixture.user(34)
            val viewer = fixture.user(35)
            val pending = fixture.user(36, approved = false)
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
            for (closed in listOf(ended, naturallyEnded)) {
                val closedPost = fixture.post(closed, leader, week = 1)
                mvc.perform(put(LIKE_PATH, closed, closedPost).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk)
                mvc.perform(delete(LIKE_PATH, closed, closedPost).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk)
            }
            for (inactive in listOf(recruiting, rejected)) {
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

    given("COM-03·MEM-05 활동 중인 소모임에 승인된 비멤버가 작성한 댓글이 있을 때") {
        then("본인 댓글 삭제와 재시도는 글 상세와 활동 목록의 댓글 수를 한 번만 줄인다") {
            val leader = fixture.user(81)
            val member = fixture.user(82)
            val author = fixture.user(83)
            val gathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 1)
            val comment = fixture.comment(post, author)
            fixture.comment(post, member)
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", post, author)
            val auth = fixture.bearer(author)

            mvc.perform(fixture.detail(gathering, post, author))
                .andExpect(jsonPath("$.commentCount").value(2))
            repeat(2) {
                mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, comment).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isNoContent).andReturn().response.contentAsString shouldBe ""
                mvc.perform(fixture.detail(gathering, post, author))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.commentCount").value(1))
                    .andExpect(jsonPath("$.likeCount").value(1))
                    .andExpect(jsonPath("$.photoUrls.length()").value(4))
            }
            mvc.perform(fixture.request(gathering, author))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].commentCount").value(1))
                .andExpect(jsonPath("$.weeks[0].completed").value(true))
            jdbc.queryForObject(
                "SELECT deleted_at FROM gathering_activity_post_comments WHERE id = ?", OffsetDateTime::class.java, comment,
            )?.toInstant() shouldBe ACTIVITY_NOW
        }

        then("인증과 작성자 권한, 경로 소속, 부모 글과 활동 종료 시각을 검증한다") {
            val leader = fixture.user(84)
            val member = fixture.user(85)
            val author = fixture.user(86)
            val pending = fixture.user(87, approved = false)
            val gathering = fixture.gathering(leader, member)
            val otherGathering = fixture.gathering(leader, member)
            val post = fixture.post(gathering, leader, week = 1)
            val otherPost = fixture.post(gathering, leader, week = 1)
            val comment = fixture.comment(post, author)
            val pendingComment = fixture.comment(post, pending)
            val auth = fixture.bearer(author)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)

            mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, comment))
                .andExpect(status().isUnauthorized)
            mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, 0).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, pendingComment)
                .header(HttpHeaders.AUTHORIZATION, fixture.bearer(pending)))
                .andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, comment)
                .header(HttpHeaders.AUTHORIZATION, fixture.bearer(leader)))
                .andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_AUTHOR_REQUIRED"))
            for ((gatheringId, postId) in listOf(gathering to otherPost, otherGathering to post)) {
                mvc.perform(delete(COMMENT_DELETE_PATH, gatheringId, postId, comment).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("GATHERING_COMMENT_NOT_FOUND"))
            }

            val ending = fixture.gathering(leader, member, endedAt = now)
            val endingPost = fixture.post(ending, leader, week = 1)
            val endingComment = fixture.comment(endingPost, author)
            mvc.perform(delete(COMMENT_DELETE_PATH, ending, endingPost, endingComment).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isNoContent)
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at = ? WHERE id = ?", now, post)
            mvc.perform(delete(COMMENT_DELETE_PATH, gathering, post, comment).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isNotFound)
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, author)
            mvc.perform(delete(COMMENT_DELETE_PATH, ending, endingPost, endingComment).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isUnauthorized)
            jdbc.queryForObject(
                "SELECT count(*) FROM gathering_activity_post_comments WHERE id IN (?, ?, ?) AND deleted_at IS NULL",
                Int::class.java, comment, endingComment, pendingComment,
            ) shouldBe 2
        }
    }

    given("COM-03 활동 중인 소모임에 인증 글을 작성할 때") {
        then("모임장과 모임멤버가 지난 주차에 사진을 순서대로 올리면 상세와 활동 주차에 반영된다") {
            val leader = fixture.user(91)
            val member = fixture.user(92)
            val gathering = fixture.gathering(leader, member)
            for (author in listOf(leader, member)) {
                val references = List(2) {
                    val reservation = mvc.perform(fixture.reserveCreation(gathering, author))
                        .andExpect(status().isCreated)
                        .andExpect(jsonPath("$.uploadHeaders['If-None-Match']").value("*"))
                        .andReturn().response
                    mapper.readTree(reservation.contentAsString).path("reference").asText().also {
                        photos.completedUploads.add(it)
                    }
                }
                val body = fixture.createBody(1, references)
                val result = mvc.perform(fixture.createPost(gathering, author, body))
                    .andExpect(status().isCreated)
                    .andExpect(jsonPath("$.authorId").value(author))
                    .andExpect(jsonPath("$.week").value(1))
                    .andExpect(jsonPath("$.photoReferences[0]").value(references[0]))
                    .andExpect(jsonPath("$.photoReferences[1]").value(references[1]))
                    .andExpect(jsonPath("$.photoUrls[0]").value("https://photos.test/${references[0]}"))
                    .andExpect(jsonPath("$.likeCount").value(0))
                    .andExpect(jsonPath("$.commentCount").value(0))
                    .andExpect(jsonPath("$.likedByMe").value(false))
                    .andReturn().response
                val id = mapper.readTree(result.contentAsString).path("id").asLong()
                result.getHeader(HttpHeaders.LOCATION) shouldBe "/api/gatherings/$gathering/posts/$id"
                mvc.perform(fixture.detail(gathering, id, leader)).andExpect(status().isOk)
                    .andExpect(jsonPath("$.photoReferences[0]").value(references[0]))
                mvc.perform(fixture.edit(gathering, id, author, body)).andExpect(status().isNoContent)
                mvc.perform(fixture.createPost(gathering, author, body)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
            }
            mvc.perform(fixture.request(gathering, member)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].completed").value(true))
                .andExpect(jsonPath("$.items.length()").value(2))
        }

        then("실패한 요청은 예약을 소비하지 않고 같은 예약의 동시 작성은 한 건만 커밋된다") {
            val leader = fixture.user(93)
            val member = fixture.user(94)
            val outsider = fixture.user(95)
            val pending = fixture.user(96, approved = false)
            val gathering = fixture.gathering(leader, member)
            val other = fixture.gathering(member, leader)
            val now = ACTIVITY_NOW.atOffset(ZoneOffset.UTC)
            val closed = fixture.gathering(member, leader, endedAt = now)
            val recruiting = fixture.gathering(leader, member, closesAt = now.plusHours(1))
            val rejected = fixture.gathering(leader)
            val reservation = mvc.perform(fixture.reserveCreation(gathering, leader))
                .andExpect(status().isCreated).andReturn().response
            val reference = mapper.readTree(reservation.contentAsString).path("reference").asText()
            val body = fixture.createBody(2, listOf(reference))

            mvc.perform(post(CREATE_PATH, gathering)).andExpect(status().isUnauthorized)
            mvc.perform(post(CREATE_RESERVATION_PATH, gathering)).andExpect(status().isUnauthorized)
            mvc.perform(fixture.createPost(gathering, pending, body)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(fixture.reserveCreation(gathering, outsider)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("GATHERING_POST_CREATE_FORBIDDEN"))
            mvc.perform(fixture.createPost(gathering, outsider, body)).andExpect(status().isForbidden)
            mvc.perform(fixture.createPost(Long.MAX_VALUE, leader, body)).andExpect(status().isNotFound)
            for (inactive in listOf(closed, recruiting, rejected)) {
                mvc.perform(fixture.createPost(inactive, leader, body)).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("GATHERING_POST_CREATE_CLOSED"))
            }
            mvc.perform(fixture.createPost(gathering, leader, fixture.createBody(3, listOf(reference))))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("GATHERING_POST_FUTURE_WEEK"))
            for (invalid in listOf(
                """{"weekNumber":2}""",
                fixture.createBody(2, emptyList()),
                fixture.createBody(2, List(11) { "photo/$it" }),
                fixture.createBody(2, listOf(reference, reference)),
                fixture.createBody(2, listOf(reference), "a".repeat(501)),
            )) {
                mvc.perform(fixture.createPost(gathering, leader, invalid)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
            mvc.perform(fixture.createPost(gathering, leader, body)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))

            photos.completedUploads.add(reference)
            mvc.perform(fixture.createPost(gathering, member, body)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
            mvc.perform(fixture.createPost(other, leader, body)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
            val legacyPost = fixture.post(gathering, leader, 1)
            val editReservation = mvc.perform(fixture.reserve(gathering, legacyPost, leader))
                .andExpect(status().isCreated).andReturn().response
            val editReference = mapper.readTree(editReservation.contentAsString).path("reference").asText()
            photos.completedUploads.add(editReference)
            mvc.perform(fixture.createPost(gathering, leader, fixture.createBody(2, listOf(editReference))))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))
            mvc.perform(fixture.edit(gathering, legacyPost, leader, body)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_PHOTO_UPLOAD"))

            val requests = List(2) { fixture.createPost(gathering, leader, body) }
            val executor = Executors.newFixedThreadPool(2)
            try {
                requests.map { request ->
                    executor.submit<Int> { mvc.perform(request).andReturn().response.status }
                }.map { it.get(10, TimeUnit.SECONDS) }.sorted() shouldBe listOf(201, 400)
            } finally {
                executor.shutdownNow()
            }
            mvc.perform(fixture.request(gathering, leader)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[1].completed").value(true))
                .andExpect(jsonPath("$.items.length()").value(2))
        }
    }

    given("OpenAPI에서 앱 활동 인증 조회 계약을 확인할 때") {
        then("Bearer 인증·경로 ID·커서·성공 및 상태별 오류를 문서화한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val doc = mapper.readTree(response.contentAsString)
            val commentDelete = doc.path("paths").path(COMMENT_DELETE_PATH).path("delete")
            commentDelete.path("security").any { it.has("userBearerAuth") } shouldBe true
            commentDelete.path("parameters").map { it.path("name").asText() }.toSet() shouldBe
                setOf("gatheringId", "postId", "commentId")
            commentDelete.path("responses").fieldNames().asSequence().toSet() shouldBe
                setOf("204", "400", "401", "403", "404", "409", "503")
            commentDelete.path("responses").path("204").has("content") shouldBe false
            for (method in listOf("put", "delete")) {
                val likeOperation = doc.path("paths").path(LIKE_PATH).path(method)
                likeOperation.path("security").any { it.has("userBearerAuth") } shouldBe true
                likeOperation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "postId")
                likeOperation.path("responses").fieldNames().asSequence().toSet()
                    .containsAll(setOf("200", "400", "401", "403", "404", "409", "503")) shouldBe true
            }
            doc.at("/components/schemas/GatheringPostLikeResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("likedByMe", "likeCount")
            val detail = doc.path("paths").path(DETAIL_PATH).path("get")
            val writeOperations = mapOf(
                DETAIL_PATH to ("put" to "204"), RESERVATION_PATH to ("post" to "201"),
                CREATE_PATH to ("post" to "201"), CREATE_RESERVATION_PATH to ("post" to "201"),
            )
            writeOperations.forEach { (path, methodAndStatus) ->
                val (method, successStatus) = methodAndStatus
                val operation = doc.path("paths").path(path).path(method)
                operation.path("security").any { it.has("userBearerAuth") } shouldBe true
                operation.path("responses").fieldNames().asSequence().toSet() shouldBe
                    setOf(successStatus, "400", "401", "403", "404", "409", "415", "503")
                operation.path("requestBody").path("required").asBoolean() shouldBe true
            }
            doc.path("paths").path(CREATE_PATH).path("post").path("responses").path("201")
                .path("headers").has("Location") shouldBe true
            doc.at("/components/schemas/GatheringPostEditRequest/properties/photoReferences/minItems").asInt() shouldBe 1
            doc.at("/components/schemas/GatheringPostEditRequest/properties/photoReferences/maxItems").asInt() shouldBe 10
            detail.path("security").any { it.has("userBearerAuth") } shouldBe true
            detail.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "postId")
            detail.path("responses").fieldNames().asSequence().toSet() shouldBe setOf("200", "400", "401", "403", "404", "503")
            val operation = doc.path("paths").path(ACTIVITY_PATH).path("get")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "cursor")
            operation.path("responses").fieldNames().asSequence().toSet()
                .containsAll(setOf("200", "400", "401", "403", "404", "409", "503")) shouldBe true
            doc.at("/components/schemas/GatheringActivityResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("weeks", "canWrite", "items", "nextCursor")
            val itemSchema = doc.at("/components/schemas/GatheringActivityPostResponse")
            itemSchema.at("/properties/createdAt/format").asText() shouldBe "date-time"
            itemSchema.path("required").map { it.asText() }.contains("photoPreviewUrls") shouldBe true
            val previews = itemSchema.at("/properties/photoPreviewUrls")
            previews.path("type").asText() shouldBe "array"
            previews.path("maxItems").asInt() shouldBe 3
            previews.at("/items/format").asText() shouldBe "uri"
            previews.at("/items/example").asText().contains("X-Amz-Expires=300") shouldBe true
            operation.at("/responses/503/description").asText().contains("GATHERING_PHOTO_UNAVAILABLE") shouldBe true
        }
        then("댓글 수정 경로·요청 본문·수정 시각 및 오류 응답을 문서화한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val doc = mapper.readTree(response.contentAsString)
            val operation = doc.path("paths").path(COMMENT_EDIT_PATH).path("patch")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe
                setOf("gatheringId", "postId", "commentId")
            operation.path("requestBody").path("required").asBoolean() shouldBe true
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe
                setOf("200", "400", "401", "403", "404", "409", "415", "503")
            doc.at("/components/schemas/GatheringCommentEditRequest/properties/body/type").asText() shouldBe "string"
            doc.at("/components/schemas/GatheringCommentEditResponse/properties/editedAt/format").asText() shouldBe "date-time"
            doc.at("/components/schemas/GatheringCommentResponse/properties/edited/type").asText() shouldBe "boolean"
            doc.at("/components/schemas/GatheringCommentResponse/properties/editedAt/format").asText() shouldBe "date-time"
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

    fun reserveCreation(gathering: Long, user: Long) =
        post(CREATE_RESERVATION_PATH, gathering)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"contentType":"image/png","sizeBytes":10,"checksumSha256":"${"A".repeat(43)}="}""")
            .header(HttpHeaders.AUTHORIZATION, bearer(user))

    fun createBody(week: Int, references: List<String>, body: String? = null): String =
        JsonMapper.builder().build().writeValueAsString(
            mapOf("weekNumber" to week, "photoReferences" to references, "body" to body),
        )

    fun createPost(gathering: Long, user: Long, body: String) = post(CREATE_PATH, gathering)
        .contentType(MediaType.APPLICATION_JSON).content(body)
        .header(HttpHeaders.AUTHORIZATION, bearer(user))

    fun edit(gathering: Long, post: Long, user: Long, body: String) = put(DETAIL_PATH, gathering, post)
        .contentType(MediaType.APPLICATION_JSON).content(body)
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")

    fun reserve(gathering: Long, postId: Long, user: Long, size: Long = 10L, contentType: String = "image/png") =
        post(RESERVATION_PATH, gathering, postId)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"contentType":"$contentType","sizeBytes":$size,"checksumSha256":"${"A".repeat(43)}="}""")
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")

    fun comment(post: Long, author: Long): Long = checkNotNull(jdbc.queryForObject(
        """
        INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at)
        VALUES (?, ?, '활동 댓글', ?) RETURNING id
        """.trimIndent(), Long::class.java, post, author, ACTIVITY_NOW.atOffset(ZoneOffset.UTC).minusMinutes(10),
    ))

    fun bearer(user: Long): String = "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}"

    fun detail(gathering: Long, post: Long, user: Long) = get(DETAIL_PATH, gathering, post)
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")

    fun request(gathering: Long, user: Long) = get(ACTIVITY_PATH, gathering)
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")

    fun comment(post: Long, author: Long, createdAt: Instant = ACTIVITY_NOW.minusSeconds(60)): Long =
        checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at)
            VALUES (?, ?, '기존 댓글', ?) RETURNING id
            """.trimIndent(), Long::class.java, post, author, createdAt.atOffset(ZoneOffset.UTC),
        ))

    fun edit(gathering: Long, post: Long, comment: Long, user: Long, body: String) =
        patch(COMMENT_EDIT_PATH, gathering, post, comment)
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)

    fun comments(gathering: Long, post: Long, user: Long) =
        get(COMMENT_LIST_PATH, gathering, post)
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(user, ACTIVITY_NOW).accessToken}")
}

@TestConfiguration(proxyBeanMethods = false)
internal class GatheringActivityClockConfiguration {
    @Bean
    @Primary
    fun gatheringActivityClock(): Clock = Clock.fixed(ACTIVITY_NOW, ZoneOffset.UTC)

    @Bean
    @Primary
    fun recordingGatheringPhotos() = RecordingGatheringPhotos()
}

internal class RecordingGatheringPhotos : GatheringPhotoReadPort, GatheringPhotoUploadPort {
    val completedUploads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun signUpload(reservation: GatheringPhotoReservation, ttl: Duration) = GatheringPhotoUpload(
        reservation.reference, "https://uploads.test/${reservation.reference}", mapOf("If-None-Match" to "*"),
        ACTIVITY_NOW.plus(ttl), reservation.expiresAt,
    )

    override fun verifyUpload(reservation: GatheringPhotoReservation) {
        if (reservation.reference !in completedUploads) throw InvalidGatheringPhotoUploadException()
    }

    val issued = java.util.concurrent.atomic.AtomicInteger()

    override fun issueReadUrl(reference: String): String {
        issued.incrementAndGet()
        return "https://photos.test/$reference"
    }
}
