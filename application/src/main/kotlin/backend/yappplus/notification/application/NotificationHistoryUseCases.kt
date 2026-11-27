package backend.yappplus.notification.application

import backend.yappplus.notification.NotificationStatus
import backend.yappplus.notification.NotificationTargetRole
import backend.yappplus.user.Position
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

enum class NotificationHistoryStatus {
    SCHEDULED, IN_PROGRESS, COMPLETED, PARTIALLY_FAILED, FAILED, NO_RECIPIENTS, NO_DEVICES, CANCELED,
}

data class NotificationHistoryCursor(val referenceAt: Instant, val id: Long)

data class NotificationHistoryRow(
    val id: Long,
    val content: String,
    val targetRole: NotificationTargetRole,
    val targetPosition: Position?,
    val internalStatus: NotificationStatus,
    val referenceAt: Instant,
)

data class NotificationHistoryItem(
    val id: Long,
    val content: String,
    val targetRole: NotificationTargetRole,
    val position: String,
    val status: NotificationHistoryStatus,
    val referenceAt: Instant,
)

data class NotificationHistoryPage(val items: List<NotificationHistoryItem>, val nextCursor: String?)

fun interface NotificationHistoryReadPort {
    fun findPage(cursor: NotificationHistoryCursor?, limit: Int): List<NotificationHistoryRow>
}

class NotificationHistoryService(private val port: NotificationHistoryReadPort) {
    fun list(cursor: String?): NotificationHistoryPage {
        val anchor = cursor?.let(::decode)
        val rows = port.findPage(anchor, PAGE_SIZE + 1)
        val page = rows.take(PAGE_SIZE)
        return NotificationHistoryPage(
            items = page.map { row ->
                NotificationHistoryItem(
                    row.id, row.content, row.targetRole, row.targetPosition?.name ?: "ALL",
                    row.internalStatus.toHistoryStatus(), row.referenceAt,
                )
            },
            nextCursor = if (rows.size > PAGE_SIZE) page.lastOrNull()?.let { encode(NotificationHistoryCursor(it.referenceAt, it.id)) } else null,
        )
    }

    private fun encode(cursor: NotificationHistoryCursor): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("v1|${cursor.referenceAt}|${cursor.id}".toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): NotificationHistoryCursor {
        if (value.isBlank() || value.length > MAX_CURSOR_LENGTH) throw InvalidNotificationHistoryCursorException()
        val parts = runCatching {
            String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split('|')
        }.getOrElse { throw InvalidNotificationHistoryCursorException() }
        if (parts.size != 3 || parts[0] != "v1") throw InvalidNotificationHistoryCursorException()
        return runCatching {
            val instant = Instant.parse(parts[1])
            val id = parts[2].toLong()
            if (instant < MIN_INSTANT || instant > MAX_INSTANT || id <= 0) throw IllegalArgumentException()
            NotificationHistoryCursor(instant, id)
        }.getOrElse { throw InvalidNotificationHistoryCursorException() }
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val MAX_CURSOR_LENGTH = 256
        val MIN_INSTANT: Instant = Instant.parse("0001-01-01T00:00:00Z")
        val MAX_INSTANT: Instant = Instant.parse("9999-12-31T23:59:59.999999Z")
    }
}

private fun NotificationStatus.toHistoryStatus(): NotificationHistoryStatus = when (this) {
    NotificationStatus.SCHEDULED -> NotificationHistoryStatus.SCHEDULED
    NotificationStatus.QUEUED, NotificationStatus.SENDING, NotificationStatus.RETRY_PENDING -> NotificationHistoryStatus.IN_PROGRESS
    NotificationStatus.COMPLETED -> NotificationHistoryStatus.COMPLETED
    NotificationStatus.PARTIALLY_FAILED -> NotificationHistoryStatus.PARTIALLY_FAILED
    NotificationStatus.FAILED -> NotificationHistoryStatus.FAILED
    NotificationStatus.NO_RECIPIENTS -> NotificationHistoryStatus.NO_RECIPIENTS
    NotificationStatus.NO_DEVICES -> NotificationHistoryStatus.NO_DEVICES
    NotificationStatus.CANCELED -> NotificationHistoryStatus.CANCELED
}

class InvalidNotificationHistoryCursorException : RuntimeException("Notification history cursor is invalid.")
