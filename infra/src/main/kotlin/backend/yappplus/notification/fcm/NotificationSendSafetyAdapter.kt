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
    @Value("\${yappplus.notification.dev-allow-all-recipients:false}") private val devAllowAllRecipients: Boolean,
) : NotificationSendSafetyPort {
    private val secrets by lazy { SecretsManagerClient.builder().region(Region.AP_NORTHEAST_2).build() }

    override fun inspectRecipients(userIds: Set<Long>): NotificationSafetyDecision = prepare().inspectRecipients(userIds)

    override fun prepare(): NotificationSendSafetyPort {
        if (environment == "prod") return NotificationSendSafetyPort { if(devAllowAllRecipients) NotificationSafetyDecision.BLOCKED else NotificationSafetyDecision.ALLOWED }
        if (environment != "dev" || firebaseSecretArn.isBlank() || expectedProjectId.isBlank() ||
            (devAllowAllRecipients && allowlistSecretArn.isNotBlank()) || (!devAllowAllRecipients && allowlistSecretArn.isBlank()))
            return NotificationSendSafetyPort { NotificationSafetyDecision.BLOCKED }
        val allowed = if(devAllowAllRecipients) emptySet() else parseAllowlist(secrets.getSecretValue(GetSecretValueRequest.builder().secretId(allowlistSecretArn).build()).secretString())
        val firebaseJson = secrets.getSecretValue(GetSecretValueRequest.builder().secretId(firebaseSecretArn).build()).secretString().toByteArray(Charsets.UTF_8)
        val actualProjectId = try { ByteArrayInputStream(firebaseJson).use { ServiceAccountCredentials.fromStream(it).projectId } }
            finally { firebaseJson.fill(0) }
        return NotificationSendSafetyPort { userIds -> evaluateDevSendSafety(actualProjectId, expectedProjectId, allowed, userIds, devAllowAllRecipients) }
    }
}

internal fun evaluateDevSendSafety(actualProjectId: String?, expectedProjectId: String,
                                   allowed: Set<Long>, recipients: Set<Long>, allowAllRecipients: Boolean = false): NotificationSafetyDecision =
    if (actualProjectId == expectedProjectId && expectedProjectId.isNotBlank() &&
        (allowAllRecipients || allowed.containsAll(recipients)))
        NotificationSafetyDecision.ALLOWED else NotificationSafetyDecision.BLOCKED

internal fun parseAllowlist(value: String): Set<Long> = value.split(',').map { part ->
    val id = part.trim().toLongOrNull()
    require(id != null && id > 0) { "Notification dev allowlist is invalid." }
    id
}.toSet()
