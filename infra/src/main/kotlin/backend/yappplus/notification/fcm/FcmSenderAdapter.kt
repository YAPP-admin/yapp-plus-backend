package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushMessage
import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.PushSendOutcome
import backend.yappplus.notification.application.PushSenderPort
import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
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
) : PushSenderPort {
    private val messaging: FirebaseMessaging by lazy {
        check(firebaseSecretArn.isNotBlank()) { "FCM credentials are not configured." }
        val secrets = SecretsManagerClient.builder().region(Region.AP_NORTHEAST_2).build()
        val json = secrets.getSecretValue(GetSecretValueRequest.builder().secretId(firebaseSecretArn).build())
            .secretString().toByteArray(Charsets.UTF_8)
        val credentials = ByteArrayInputStream(json).use(GoogleCredentials::fromStream)
        json.fill(0)
        val app = FirebaseApp.initializeApp(FirebaseOptions.builder().setCredentials(credentials).build(), "yappplus-notification")
        FirebaseMessaging.getInstance(app)
    }

    override fun send(message: PushMessage): PushResult = sendWithRetryAfter(message).result

    override fun sendWithRetryAfter(message: PushMessage): PushSendOutcome {
        check(sendEnabled) { "FCM sending is disabled." }
        val payload = Message.builder()
            .setToken(message.registrationToken)
            .setNotification(Notification.builder().setBody(message.content).build())
            .putData("notificationId", message.notificationId.toString())
            .build()
        return try {
            messaging.send(payload)
            PushSendOutcome(PushResult.ACCEPTED)
        } catch (exception: FirebaseMessagingException) {
            val result = when (exception.messagingErrorCode) {
                MessagingErrorCode.UNREGISTERED -> PushResult.INVALID_REGISTRATION
                MessagingErrorCode.QUOTA_EXCEEDED, MessagingErrorCode.UNAVAILABLE, MessagingErrorCode.INTERNAL -> PushResult.RETRYABLE_FAILURE
                else -> PushResult.PERMANENT_FAILURE
            }
            val retryAfter = if (result == PushResult.RETRYABLE_FAILURE) {
                exception.httpResponse?.headers?.entries?.firstOrNull { it.key.equals("Retry-After", true) }
                    ?.value?.toString()?.trim('[', ']')?.let { value ->
                        value.toLongOrNull() ?: runCatching {
                            (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - Instant.now().epochSecond)
                                .coerceAtLeast(0)
                        }.getOrNull()
                    }
            } else null
            PushSendOutcome(result, retryAfter)
        }
    }
}
