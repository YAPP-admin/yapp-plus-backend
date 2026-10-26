package backend.yappplus.post.application

import backend.yappplus.post.PostCategoryCode
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64

data class UserPostListItem(
    val postId: Long,
    val type: PostCategoryCode,
    val title: String,
    val createdAt: Instant,
    val publishedAt: Instant,
    val deadlineDate: LocalDate?,
)

data class UserPostCursor(val userId: Long, val type: String, val publishedAt: Instant, val postId: Long)
data class UserPostPage(val items: List<UserPostListItem>, val totalPostCount: Long)
data class UserPostListItemView(val postId: Long, val type: String, val title: String, val createdDate: LocalDate, val daysUntilDeadline: Long?)
data class UserPostListView(val totalPostCount: Long, val items: List<UserPostListItemView>, val nextCursor: String?)
data class UserPostImageRecord(val imageKey: String, val filename: String, val contentType: String, val sizeBytes: Long, val displayOrder: Int)
data class UserPostAssignmentRecord(val deadlineDate: LocalDate, val positions: List<String>, val submissionUrl: String, val submissionLinkText: String)
data class UserPostDetailRecord(
    val postId: Long, val type: PostCategoryCode, val title: String, val contentMarkdown: String,
    val createdAt: Instant, val assignment: UserPostAssignmentRecord?, val images: List<UserPostImageRecord>,
    val readCount: Long, val read: Boolean,
)
data class UserPostImageView(
    val imageKey: String, val filename: String, val contentType: String, val sizeBytes: Long,
    val displayOrder: Int, val readUrl: String, val readUrlExpiresAt: Instant,
)
data class UserPostDetailView(
    val postId: Long, val type: String, val title: String, val contentMarkdown: String,
    val createdDate: LocalDate, val assignment: UserPostAssignmentRecord?, val images: List<UserPostImageView>,
    val readCount: Long, val read: Boolean,
)
class UserPostNotFoundException : RuntimeException("공지 글을 찾을 수 없습니다.")
class UserPostAcknowledgementFailedException(cause: Throwable) : RuntimeException("공지 읽음 처리에 실패했습니다.", cause)

interface UserPostAcknowledgementPort {
    /** Returns false when the post is absent or the user is not currently entitled to read it. */
    fun acknowledge(userId: Long, postId: Long): Boolean
}

class UserPostAcknowledgementService(private val port: UserPostAcknowledgementPort) {
    fun acknowledge(userId: Long, postId: Long) {
        require(userId > 0) { "userId must be positive." }
        if (!port.acknowledge(userId, postId)) throw UserPostNotFoundException()
    }
}

/** The same access decision is used by list, detail, and acknowledgement use cases. */
interface UserPostAccessPort {
    fun <T : Any> withActiveUser(userId: Long, block: () -> T): T = block()
    fun canRead(userId: Long, postId: Long): Boolean
    fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int): UserPostPage
    fun findVisibleDetail(userId: Long, postId: Long): UserPostDetailRecord?
}

class UserPostService(private val port: UserPostAccessPort, private val storage: PostImageStoragePort, private val clock: Clock) {
    fun canRead(userId: Long, postId: Long): Boolean = port.canRead(userId, postId)

    fun findDetail(userId: Long, postId: Long): UserPostDetailView = port.withActiveUser(userId) {
        findDetailAuthorized(userId, postId)
    }

    private fun findDetailAuthorized(userId: Long, postId: Long): UserPostDetailView {
        require(userId > 0) { "userId must be positive." }
        val detail = port.findVisibleDetail(userId, postId) ?: throw UserPostNotFoundException()
        return UserPostDetailView(
            detail.postId, detail.type.value, detail.title, detail.contentMarkdown,
            detail.createdAt.atZone(SEOUL).toLocalDate(), detail.assignment,
            detail.images.map { image ->
                val download = storage.presignGet(image.imageKey, Duration.ofMinutes(5))
                UserPostImageView(image.imageKey, image.filename, image.contentType, image.sizeBytes,
                    image.displayOrder, download.url, download.expiresAt)
            },
            detail.readCount, detail.read,
        )
    }

    fun findList(userId: Long, type: String, cursor: String?): UserPostListView {
        require(userId > 0) { "userId must be positive." }
        require(type in TYPES) { "Unsupported post type filter." }
        val decoded = cursor?.let(::decodeCursor)
        if (decoded != null && (decoded.userId != userId || decoded.type != type)) throw InvalidCursorException()
        val page = port.findVisiblePage(userId, type.takeUnless { it == "ALL" }?.let(::PostCategoryCode), decoded, 21)
        val items = page.items.take(20)
        val today = LocalDate.now(clock.withZone(SEOUL))
        return UserPostListView(
            page.totalPostCount,
            items.map {
                UserPostListItemView(it.postId, it.type.value, it.title, it.createdAt.atZone(SEOUL).toLocalDate(),
                    it.deadlineDate?.let { date -> ChronoUnit.DAYS.between(today, date) })
            },
            if (page.items.size > 20) items.lastOrNull()?.let {
                encodeCursor(UserPostCursor(userId, type, it.publishedAt, it.postId))
            } else null,
        )
    }

    private fun decodeCursor(value: String): UserPostCursor {
        val parts = runCatching { String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split('|') }
            .getOrElse { throw InvalidCursorException() }
        if (parts.size != 5 || parts[0] != "v1") throw InvalidCursorException()
        return runCatching {
            UserPostCursor(parts[1].toLong(), parts[2], Instant.parse(parts[3]), parts[4].toLong())
        }.getOrElse { throw InvalidCursorException() }
            .also { if (it.userId <= 0 || it.postId <= 0 || it.type !in TYPES) throw InvalidCursorException() }
    }

    private fun encodeCursor(cursor: UserPostCursor): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        "v1|${cursor.userId}|${cursor.type}|${cursor.publishedAt}|${cursor.postId}".toByteArray(StandardCharsets.UTF_8),
    )

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
        val TYPES = setOf("ALL", "SESSION", "ASSIGNMENT", "OPERATION")
    }
}
