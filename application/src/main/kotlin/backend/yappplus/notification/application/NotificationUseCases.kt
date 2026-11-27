package backend.yappplus.notification.application

import backend.yappplus.notification.NotificationAudience
import backend.yappplus.notification.NotificationContent
import backend.yappplus.notification.NotificationDraft
import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.NotificationStatus
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class CreateNotificationCommand(
    val staffId: Long,
    val idempotencyKey: String,
    val content: String,
    val audience: NotificationAudience,
    val scheduledAt: Instant?,
)

data class CreatedNotification(val id: Long, val status: NotificationStatus, val scheduledAt: Instant?)
data class DeviceRegistrationCommand(
    val userId: Long,
    val sessionId: UUID,
    val installationId: String,
    val platform: DevicePlatform,
    val registrationToken: String,
)
enum class DevicePlatform { ANDROID, IOS }

interface NotificationPort {
    fun create(staffId: Long, idempotencyKey: String, draft: NotificationDraft): CreatedNotification
    fun cancel(id: Long, now: Instant): CancelResult
    fun registerDevice(command: DeviceRegistrationCommand, now: Instant)
    fun removeDevice(userId: Long, sessionId: UUID, installationId: String)
    fun dispatchDue(now: Instant, limit: Int, sender: PushSenderPort): DispatchSummary
}

enum class CancelResult { CANCELED, ALREADY_CANCELED, NOT_FOUND, CONFLICT }
data class DispatchSummary(
    val processed: Int,
    val overdue: Long,
    val resolved: Int = 0,
    val finalFailures: Int = 0,
    val pending: Long = 0,
    val oldestDelaySeconds: Long = 0,
    val recoveredLeases: Int = 0,
    val safetyBlocked: Int = 0,
)

data class PushMessage(
    val notificationId: Long,
    val content: String,
    val registrationToken: String,
    val sessionId: Long? = null,
    val reminderKind: SessionReminderKind? = null,
    val expiresAt: Instant? = null,
    val title: String? = null,
    val settlementId: Long? = null,
    val afterpartyId: Long? = null,
    val settlementKind: String? = null,
    val payload: NotificationPushPayload? = null,
)
enum class PushResult { ACCEPTED, INVALID_REGISTRATION, RETRYABLE_FAILURE, PERMANENT_FAILURE }
data class PushSendOutcome(val result: PushResult, val retryAfterSeconds: Long? = null)
fun interface PushSenderPort {
    fun send(message: PushMessage): PushResult
    fun sendWithRetryAfter(message: PushMessage): PushSendOutcome = PushSendOutcome(send(message))
}

enum class NotificationSafetyDecision { ALLOWED, BLOCKED }
fun interface NotificationSendSafetyPort {
    fun inspectRecipients(userIds: Set<Long>): NotificationSafetyDecision
    /** Load external configuration before a worker opens a database transaction/gate. */
    fun prepare(): NotificationSendSafetyPort = this
}

class NotificationService(
    private val port: NotificationPort,
    private val sender: PushSenderPort,
    private val clock: Clock,
) {
    fun create(command: CreateNotificationCommand): CreatedNotification {
        require(command.staffId > 0)
        require(command.idempotencyKey.isNotBlank() && command.idempotencyKey.length <= 100)
        val draft = NotificationDraft(NotificationContent(command.content), command.audience, command.scheduledAt, clock.instant())
        return port.create(command.staffId, command.idempotencyKey, draft)
    }

    fun cancel(id: Long): CancelResult {
        require(id > 0)
        return port.cancel(id, clock.instant())
    }

    fun register(command: DeviceRegistrationCommand) {
        require(command.userId > 0)
        require(command.installationId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(command.registrationToken.isNotBlank() && command.registrationToken.toByteArray(Charsets.UTF_8).size <= 4096)
        require(command.registrationToken.none { it.isWhitespace() || Character.isISOControl(it) })
        port.registerDevice(command, clock.instant())
    }

    fun removeDevice(userId: Long, sessionId: UUID, installationId: String) {
        require(installationId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        port.removeDevice(userId, sessionId, installationId)
    }

    fun dispatch(limit: Int = 100): DispatchSummary = port.dispatchDue(clock.instant(), limit, sender)
}

class NotificationIdempotencyConflictException : RuntimeException("Idempotency key has different content.")
class NotificationDeviceConflictException : RuntimeException("Device registration conflicts with another installation.")
class NotificationSessionInvalidException : RuntimeException("Session is invalid or expired.")
class NotificationStorageException(cause: Throwable) : RuntimeException("Notification storage is unavailable.", cause)
class NotificationInfrastructureException(cause: Throwable) : RuntimeException("Notification infrastructure is unavailable.", cause)
