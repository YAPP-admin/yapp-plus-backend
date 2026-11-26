package backend.yappplus.post.application

import backend.yappplus.notification.application.DispatchSummary
import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.PushSendOutcome
import java.time.Clock
import java.time.Instant

class PostPushStorageException(cause: Throwable) : RuntimeException("Post push storage is unavailable.", cause)
class PostPushInfrastructureException(cause: Throwable) : RuntimeException("Post push infrastructure is unavailable.", cause)

data class PostPushMessage(
    val postId: Long,
    val deliveryId: Long,
    val title: String,
    val registrationToken: String,
    val payload: backend.yappplus.notification.application.NotificationPushPayload? = null,
)

fun interface PostPushSenderPort {
    fun sendPostWithRetryAfter(message: PostPushMessage): PushSendOutcome
}

interface PostPushDispatchPort {
    fun dispatchDue(now: Instant, limit: Int, sender: PostPushSenderPort, canStartCall: () -> Boolean): DispatchSummary
}

class PostPushService(
    private val port: PostPushDispatchPort,
    private val sender: PostPushSenderPort,
    private val clock: Clock,
) {
    fun dispatch(limit: Int = 100, canStartCall: () -> Boolean = { true }): DispatchSummary =
        port.dispatchDue(clock.instant(), limit, sender, canStartCall)
}
