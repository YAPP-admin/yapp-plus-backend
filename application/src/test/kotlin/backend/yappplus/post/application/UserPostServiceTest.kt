package backend.yappplus.post.application

import backend.yappplus.post.PostCategoryCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.collections.shouldContainExactly
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.Duration

internal class UserPostServiceTest : BehaviorSpec({
    val publishedAt = Instant.parse("2026-10-24T12:00:00Z")
    val today = LocalDate.of(2026, 10, 26)
    val records = (1L..21L).map { id ->
        UserPostListItem(id, PostCategoryCode.ASSIGNMENT, "과제 $id", publishedAt, publishedAt, today.minusDays(1))
    }.reversed()
    var visibleDetail: UserPostDetailRecord? = null
    val presignedKeys = mutableListOf<String>()
    val port = object : UserPostAccessPort {
        override fun canRead(userId: Long, postId: Long) = userId == 7L && postId in 1L..21L
        override fun findVisibleDetail(userId: Long, postId: Long): UserPostDetailRecord? =
            visibleDetail?.takeIf { userId == 7L && postId == it.postId }
        override fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int): UserPostPage {
            val available = records.filter { cursor == null || it.postId < cursor.postId }
            return UserPostPage(available.take(size), records.size.toLong())
        }
    }
    val storage = object : PostImageStoragePort {
        override fun presignGet(imageKey: String, ttl: Duration): PresignedPostImageDownload {
            ttl shouldBe Duration.ofMinutes(5)
            presignedKeys += imageKey
            return PresignedPostImageDownload("https://image.example.test/$imageKey", Instant.parse("2026-10-26T00:05:00Z"))
        }
        override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): PresignedPostImageUpload = error("unused")
        override fun inspect(imageKey: String): InspectedPostImage = error("unused")
        override fun readPrefix(imageKey: String, maximumBytes: Int): ByteArray = error("unused")
        override fun delete(imageKey: String) = Unit
    }
    val service = UserPostService(port, storage, Clock.fixed(Instant.parse("2026-10-25T15:00:00Z"), ZoneId.of("UTC")))

    given("상세 권한 결과에 첨부 이미지가 있을 때") {
        visibleDetail = UserPostDetailRecord(42, PostCategoryCode.ASSIGNMENT, "과제", "본문", publishedAt,
            UserPostAssignmentRecord(today, listOf("PM"), "https://submit.example.test", "제출하기"),
            listOf(UserPostImageRecord("key-1", "a.png", "image/png", 10, 0)), 3, true)
        then("권한 없는 요청은 URL을 발급하지 않고 승인된 요청만 5분 URL을 반환한다") {
            shouldThrow<UserPostNotFoundException> { service.findDetail(8, 42) }
            presignedKeys shouldBe emptyList()
            val result = service.findDetail(7, 42)
            result.images.single().readUrl shouldBe "https://image.example.test/key-1"
            result.images.single().readUrlExpiresAt shouldBe Instant.parse("2026-10-26T00:05:00Z")
            result.assignment!!.positions shouldContainExactly listOf("PM")
            result.readCount shouldBe 3
            result.read shouldBe true
            presignedKeys shouldContainExactly listOf("key-1")
            visibleDetail = null
            shouldThrow<UserPostNotFoundException> { service.findDetail(7, 42) }
            presignedKeys shouldContainExactly listOf("key-1")
        }
    }

    given("같은 게시 시각의 과제 21건이 있을 때") {
        `when`("첫 20건과 다음 페이지를 조회하면") {
            val first = service.findList(7L, "ASSIGNMENT", null)
            val second = service.findList(7L, "ASSIGNMENT", first.nextCursor)
            then("ID 순서와 전체 건수를 유지하고 지난 마감일은 음수로 표시한다") {
                first.items.map { it.postId } shouldBe (21L downTo 2L).toList()
                second.items.map { it.postId } shouldBe listOf(1L)
                first.totalPostCount shouldBe 21
                second.totalPostCount shouldBe 21
                first.items.first().createdDate shouldBe LocalDate.of(2026, 10, 24)
                first.items.first().daysUntilDeadline shouldBe -1
                second.nextCursor shouldBe null
            }
            then("다른 사용자나 필터의 cursor는 거부한다") {
                shouldThrow<InvalidCursorException> { service.findList(8L, "ASSIGNMENT", first.nextCursor) }
                shouldThrow<InvalidCursorException> { service.findList(7L, "ALL", first.nextCursor) }
            }
        }
    }
})

internal class UserPostAcknowledgementServiceTest : BehaviorSpec({
    val accepted = mutableSetOf<Pair<Long, Long>>()
    var authorized = true
    val service = UserPostAcknowledgementService(object : UserPostAcknowledgementPort {
        override fun acknowledge(userId: Long, postId: Long): Boolean {
            if (!authorized) return false
            accepted += userId to postId
            return true
        }
    })

    given("회원에게 현재 공지 열람 권한이 있을 때") {
        `when`("같은 공지를 반복해서 읽음 처리하면") {
            service.acknowledge(7, 42)
            service.acknowledge(7, 42)
            then("모두 성공하고 포트에는 같은 회원과 공지 ID가 전달된다") {
                accepted shouldBe setOf(7L to 42L)
            }
        }
        `when`("이전에 읽은 뒤 현재 권한을 잃으면") {
            authorized = false
            then("기록 유무와 관계없이 공지를 찾을 수 없다는 오류를 반환한다") {
                shouldThrow<UserPostNotFoundException> { service.acknowledge(7, 42) }
            }
        }
    }
})
