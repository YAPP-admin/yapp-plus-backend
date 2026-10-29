package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.NotificationSafetyDecision
import backend.yappplus.notification.application.NotificationSendSafetyPort
import com.google.auth.oauth2.ServiceAccountCredentials
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest
import java.io.ByteArrayInputStream

@Component
class NotificationSendSafetyAdapter(
    @Value("\${yappplus.notification.environment:local}") private val environment: String,
    @Value("\${yappplus.notification.dev-allowlist-secret-arn:}") private val allowlistSecretArn: String,
    @Value("\${yappplus.notification.firebase-secret-arn:}") private val firebaseSecretArn: String,
    @Value("\${yappplus.notification.expected-firebase-project-id:}") private val expectedProjectId: String,
) : NotificationSendSafetyPort {
    private val secrets by lazy { SecretsManagerClient.builder().region(Region.AP_NORTHEAST_2).build() }

    override fun inspectRecipients(userIds: Set<Long>): NotificationSafetyDecision {
        if (environment == "prod" || userIds.isEmpty()) return NotificationSafetyDecision.ALLOWED
        if (allowlistSecretArn.isBlank() || firebaseSecretArn.isBlank() || expectedProjectId.isBlank()) {
            return NotificationSafetyDecision.BLOCKED
        }
        val allowed = parseAllowlist(secrets.getSecretValue(GetSecretValueRequest.builder().secretId(allowlistSecretArn).build()).secretString())
        val firebaseJson = secrets.getSecretValue(GetSecretValueRequest.builder().secretId(firebaseSecretArn).build())
            .secretString().toByteArray(Charsets.UTF_8)
        val actualProjectId = try {
            ByteArrayInputStream(firebaseJson).use { ServiceAccountCredentials.fromStream(it).projectId }
        } finally {
            firebaseJson.fill(0)
        }
        return evaluateDevSendSafety(actualProjectId, expectedProjectId, allowed, userIds)
    }
}

internal fun evaluateDevSendSafety(actualProjectId: String?, expectedProjectId: String,
                                   allowed: Set<Long>, recipients: Set<Long>): NotificationSafetyDecision =
    if (actualProjectId == expectedProjectId && expectedProjectId.isNotBlank() && allowed.containsAll(recipients))
        NotificationSafetyDecision.ALLOWED else NotificationSafetyDecision.BLOCKED

internal fun parseAllowlist(value: String): Set<Long> = value.split(',').map { part ->
    val id = part.trim().toLongOrNull()
    require(id != null && id > 0) { "Notification dev allowlist is invalid." }
    id
}.toSet()
