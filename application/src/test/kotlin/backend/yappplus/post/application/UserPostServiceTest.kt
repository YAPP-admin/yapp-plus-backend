package backend.yappplus.post.application

import backend.yappplus.post.PostCategoryCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class UserPostServiceTest : BehaviorSpec({
    val publishedAt = Instant.parse("2026-10-24T12:00:00Z")
    val today = LocalDate.of(2026, 10, 26)
    val records = (1L..21L).map { id ->
        UserPostListItem(id, PostCategoryCode.ASSIGNMENT, "과제 $id", publishedAt, publishedAt, today.minusDays(1))
    }.reversed()
    val port = object : UserPostAccessPort {
        override fun canRead(userId: Long, postId: Long) = userId == 7L && postId in 1L..21L
        override fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int): UserPostPage {
            val available = records.filter { cursor == null || it.postId < cursor.postId }
            return UserPostPage(available.take(size), records.size.toLong())
        }
    }
    val service = UserPostService(port, Clock.fixed(Instant.parse("2026-10-25T15:00:00Z"), ZoneId.of("UTC")))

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
