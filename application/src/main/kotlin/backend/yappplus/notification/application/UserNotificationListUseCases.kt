package backend.yappplus.notification.application

import backend.yappplus.notification.SessionReminderKind

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64

class InvalidUserNotificationCursorException : RuntimeException("User notification cursor is invalid.")
const val POST_NOTIFICATION_CONTENT = "새 공지가 올라왔어요. 게시판을 확인해 주세요."

data class UserNotificationAnchor(val createdAt: Instant, val recipientId: Long)
enum class UserNotificationType { GENERAL, POST, SESSION_REMINDER, SETTLEMENT, IMPROMPTU_SCHEDULE }
enum class NotificationNavigationTarget { SESSION_SCHEDULE, SETTLEMENT, NOTIFICATION_LIST, HOME, POST_DETAIL, AFTERPARTY_DETAIL, IMPROMPTU_DETAIL }
data class UserNotificationRow(
    val id: Long,
    val content: String,
    val createdAt: Instant,
    val type: UserNotificationType = UserNotificationType.GENERAL,
    val postId: Long? = null,
    val sessionId: Long? = null,
    val reminderKind: SessionReminderKind? = null,
    val settlementId: Long? = null,
    val afterpartyId: Long? = null,
    val title: String? = null,
    val settlementKind: String? = null,
    val navigationTarget: NotificationNavigationTarget? = null,
    val impromptuId: Long? = null,
)
data class UserNotificationItem(
    val id: Long,
    val content: String,
    val sentDate: LocalDate,
    val type: UserNotificationType = UserNotificationType.GENERAL,
    val postId: Long? = null,
    val sessionId: Long? = null,
    val reminderKind: SessionReminderKind? = null,
    val settlementId: Long? = null,
    val afterpartyId: Long? = null,
    val title: String? = null,
    val settlementKind: String? = null,
    val navigationTarget: NotificationNavigationTarget? = null,
    val impromptuId: Long? = null,
)
data class UserNotificationPage(val items: List<UserNotificationItem>, val nextCursor: String?)

fun interface UserNotificationListPort {
    fun find(userId: Long, anchor: UserNotificationAnchor?, limit: Int): List<UserNotificationRow>
}

class UserNotificationListService(private val port: UserNotificationListPort) {
    fun find(userId: Long, cursor: String?): UserNotificationPage {
        require(userId > 0)
        val anchor = cursor?.let { decode(it, userId) }
        val rows = port.find(userId, anchor, PAGE_SIZE + 1)
        val page = rows.take(PAGE_SIZE)
        return UserNotificationPage(
            page.map { UserNotificationItem(it.id, it.content, LocalDate.ofInstant(it.createdAt, SEOUL), it.type, it.postId, it.sessionId, it.reminderKind, it.settlementId, it.afterpartyId, it.title, it.settlementKind, it.navigationTarget, it.impromptuId) },
            if (rows.size > PAGE_SIZE) page.lastOrNull()?.let { encode(userId, it) } else null,
        )
    }

    private fun decode(value: String, userId: Long): UserNotificationAnchor {
        if (value.isEmpty() || value.length > MAX_CURSOR_LENGTH) throw InvalidUserNotificationCursorException()
        val bytes = try { Base64.getUrlDecoder().decode(value) } catch (_: IllegalArgumentException) {
            throw InvalidUserNotificationCursorException()
        }
        if (bytes.size > MAX_DECODED_LENGTH) throw InvalidUserNotificationCursorException()
        val decoded = try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { throw InvalidUserNotificationCursorException() }
        val parts = decoded.split('|')
        if (parts.size != 4 || parts[0] != "v1" || parts[1].toLongOrNull() != userId) {
            throw InvalidUserNotificationCursorException()
        }
        val at = runCatching { Instant.parse(parts[2]) }.getOrElse { throw InvalidUserNotificationCursorException() }
        val year = runCatching { at.atOffset(ZoneOffset.UTC).year }.getOrElse { throw InvalidUserNotificationCursorException() }
        if (year !in 1..9999) throw InvalidUserNotificationCursorException()
        val id = parts[3].toLongOrNull()?.takeIf { it > 0 } ?: throw InvalidUserNotificationCursorException()
        return UserNotificationAnchor(at, id)
    }

    private fun encode(userId: Long, row: UserNotificationRow): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("v1|$userId|${row.createdAt}|${row.id}".toByteArray(StandardCharsets.UTF_8))

    private companion object {
        const val PAGE_SIZE = 20
        const val MAX_CURSOR_LENGTH = 256
        const val MAX_DECODED_LENGTH = 160
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
