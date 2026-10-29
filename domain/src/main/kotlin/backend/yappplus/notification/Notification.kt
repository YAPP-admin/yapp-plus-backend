package backend.yappplus.notification

import backend.yappplus.user.Position
import java.time.Instant

enum class NotificationTargetRole { ALL_USERS, PLAYER, OB_AND_PLAYER, COMPLETED_MEMBER }

data class NotificationAudience(val role: NotificationTargetRole, val position: Position? = null)

@JvmInline
value class NotificationContent(val value: String) {
    init {
        require(value.isNotBlank()) { "Notification content must not be blank." }
        require(value.codePointCount(0, value.length) <= 120) { "Notification content exceeds 120 characters." }
    }
}

enum class NotificationStatus {
    SCHEDULED, QUEUED, SENDING, RETRY_PENDING,
    COMPLETED, PARTIALLY_FAILED, FAILED, NO_RECIPIENTS, NO_DEVICES, CANCELED,
}

data class NotificationDraft(
    val content: NotificationContent,
    val audience: NotificationAudience,
    val scheduledAt: Instant?,
    val createdAt: Instant,
) {
    init {
        require(scheduledAt == null || scheduledAt.isAfter(createdAt)) { "Scheduled time must be in the future." }
    }

    val initialStatus: NotificationStatus
        get() = if (scheduledAt == null) NotificationStatus.QUEUED else NotificationStatus.SCHEDULED
}

object NotificationOutcome {
    fun determine(recipientCount: Int, deviceCount: Int, accepted: Int, permanentlyFailed: Int, retryPending: Int): NotificationStatus {
        require(recipientCount >= 0 && deviceCount >= 0 && accepted >= 0 && permanentlyFailed >= 0 && retryPending >= 0)
        require(accepted + permanentlyFailed + retryPending <= deviceCount)
        if (recipientCount == 0) return NotificationStatus.NO_RECIPIENTS
        if (deviceCount == 0) return NotificationStatus.NO_DEVICES
        if (retryPending > 0) return NotificationStatus.RETRY_PENDING
        return when {
            accepted > 0 && permanentlyFailed > 0 -> NotificationStatus.PARTIALLY_FAILED
            accepted > 0 -> NotificationStatus.COMPLETED
            else -> NotificationStatus.FAILED
        }
    }
}
