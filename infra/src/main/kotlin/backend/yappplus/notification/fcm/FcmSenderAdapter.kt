package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushMessage
import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.PushSendOutcome
import backend.yappplus.notification.application.PushSenderPort
import backend.yappplus.post.application.PostPushMessage
import backend.yappplus.post.application.PostPushSenderPort
import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.Aps
import com.google.firebase.messaging.ApsAlert
import com.google.firebase.messaging.ApnsConfig
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.MessagingErrorCode
import com.google.firebase.messaging.Notification
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest
import java.io.ByteArrayInputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.Instant

@Component
class FcmSenderAdapter(
    @Value("\${yappplus.notification.send-enabled:false}") private val sendEnabled: Boolean,
    @Value("\${yappplus.notification.firebase-secret-arn:}") private val firebaseSecretArn: String,
    @Value("\${yappplus.notification.environment:local}") private val environment: String,
    @Value("\${yappplus.notification.expected-firebase-project-id:}") private val expectedProjectId: String,
) : PushSenderPort, PostPushSenderPort {
    private val messaging: FirebaseMessaging by lazy {
        check(firebaseSecretArn.isNotBlank()) { "FCM credentials are not configured." }
        val secrets = SecretsManagerClient.builder().region(Region.AP_NORTHEAST_2).build()
        val json = secrets.getSecretValue(GetSecretValueRequest.builder().secretId(firebaseSecretArn).build())
            .secretString().toByteArray(Charsets.UTF_8)
        val credentials = ByteArrayInputStream(json).use(ServiceAccountCredentials::fromStream)
        json.fill(0)
        check(isApprovedFirebaseProject(environment, credentials.projectId, expectedProjectId)) {
            "Firebase project does not match the approved environment."
        }
        val app = FirebaseApp.initializeApp(FirebaseOptions.builder().setCredentials(credentials).build(), "yappplus-notification")
        FirebaseMessaging.getInstance(app)
    }

    override fun send(message: PushMessage): PushResult = sendWithRetryAfter(message).result

    override fun sendWithRetryAfter(message: PushMessage): PushSendOutcome {
        check(sendEnabled) { "FCM sending is disabled." }
        val payload = buildNotificationMessage(message)
        return try {
            messaging.send(payload)
            PushSendOutcome(PushResult.ACCEPTED)
        } catch (exception: FirebaseMessagingException) {
            val retryAfter = if (exception.messagingErrorCode in setOf(MessagingErrorCode.QUOTA_EXCEEDED,
                    MessagingErrorCode.UNAVAILABLE, MessagingErrorCode.INTERNAL)) {
                exception.httpResponse?.headers?.entries?.firstOrNull { it.key.equals("Retry-After", true) }
                    ?.value?.toString()?.trim('[', ']')?.let { value ->
                        value.toLongOrNull() ?: runCatching {
                            (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - Instant.now().epochSecond)
                                .coerceAtLeast(0)
                        }.getOrNull()
                    }
            } else null
            classifyFcmFailure(exception.messagingErrorCode, retryAfter)
        }
    }

    override fun sendPostWithRetryAfter(message: PostPushMessage): PushSendOutcome {
        check(sendEnabled) { "FCM sending is disabled." }
        val payload = buildPostMessage(message)
        return try {
            messaging.send(payload)
            PushSendOutcome(PushResult.ACCEPTED)
        } catch (exception: FirebaseMessagingException) {
            val retryAfter = if (exception.messagingErrorCode in setOf(MessagingErrorCode.QUOTA_EXCEEDED,
                    MessagingErrorCode.UNAVAILABLE, MessagingErrorCode.INTERNAL)) {
                exception.httpResponse?.headers?.entries?.firstOrNull { it.key.equals("Retry-After", true) }
                    ?.value?.toString()?.trim('[', ']')?.let { value ->
                        value.toLongOrNull() ?: runCatching {
                            (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - Instant.now().epochSecond)
                                .coerceAtLeast(0)
                        }.getOrNull()
                    }
            } else null
            classifyFcmFailure(exception.messagingErrorCode, retryAfter)
        }
    }
}

internal fun isApprovedFirebaseProject(environment: String, actualProjectId: String?, expectedProjectId: String): Boolean =
    environment in setOf("dev", "prod") && expectedProjectId.isNotBlank() && actualProjectId == expectedProjectId

internal fun buildNotificationMessage(message: PushMessage, now: Instant = Instant.now()): Message {
    val builder = Message.builder().setToken(message.registrationToken)
        .setNotification(Notification.builder().setTitle(message.title).setBody(message.content).build())
        .putData("notificationId", message.notificationId.toString())
    if (message.settlementId != null) {
        val title = requireNotNull(message.title)
        require(title.codePointCount(0,title.length)<=100 && message.content.codePointCount(0,message.content.length)<=256)
        val size = title.toByteArray(Charsets.UTF_8).size + message.content.toByteArray(Charsets.UTF_8).size + 1024
        require(size<=4096)
        builder.putData("source","SETTLEMENT").putData("settlementId",message.settlementId.toString())
            .putData("afterpartyId",requireNotNull(message.afterpartyId).toString()).putData("settlementKind",requireNotNull(message.settlementKind))
            .putData("navigationTarget","SETTLEMENT")
    }
    val reminderKind = message.reminderKind
    if (reminderKind != null) {
        val expiresAt = requireNotNull(message.expiresAt)
        require(expiresAt > now) { "Session reminder expired before FCM submission." }
        builder.putData("source", "SESSION_REMINDER")
            .putData("sessionId", requireNotNull(message.sessionId).toString())
            .putData("reminderKind", reminderKind.name)
            .putData("navigationTarget", "SESSION_SCHEDULE")
            .setAndroidConfig(AndroidConfig.builder().setTtl(java.time.Duration.between(now, expiresAt).toMillis()).build())
            .setApnsConfig(ApnsConfig.builder().setAps(Aps.builder().setAlert(ApsAlert.builder().setBody(message.content).build()).build()).putHeader("apns-expiration", expiresAt.epochSecond.toString()).build())
    }
    return builder.build()
}

internal fun buildPostMessage(message: PostPushMessage): Message = Message.builder()
    .setToken(message.registrationToken)
    .setNotification(Notification.builder().setTitle(message.title).build())
    .putData("source", "POST")
    .putData("postId", message.postId.toString())
    .putData("postPushDeliveryId", message.deliveryId.toString())
    .build()

internal fun classifyFcmFailure(code: MessagingErrorCode?, retryAfterSeconds: Long?): PushSendOutcome = when (code) {
    MessagingErrorCode.UNREGISTERED -> PushSendOutcome(PushResult.INVALID_REGISTRATION)
    MessagingErrorCode.QUOTA_EXCEEDED -> PushSendOutcome(PushResult.RETRYABLE_FAILURE, maxOf(60, retryAfterSeconds ?: 0))
    MessagingErrorCode.UNAVAILABLE, MessagingErrorCode.INTERNAL -> PushSendOutcome(PushResult.RETRYABLE_FAILURE, retryAfterSeconds)
    else -> PushSendOutcome(PushResult.PERMANENT_FAILURE)
}
