package backend.yappplus.auth.apple

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import java.time.Clock
import java.time.Instant

internal enum class AppleAccountEventType(val wireValue: String) {
    EMAIL_ENABLED("email-enabled"),
    EMAIL_DISABLED("email-disabled"),
    CONSENT_REVOKED("consent-revoked"),
    ACCOUNT_DELETED("account-deleted"),
    ;

    companion object {
        fun fromWire(value: String): AppleAccountEventType? = entries.firstOrNull { it.wireValue == value }
    }
}

internal data class VerifiedAppleAccountEvent(
    val notificationId: String,
    val primaryAppId: String,
    val subject: String,
    val type: AppleAccountEventType?,
    val issuedAt: Instant,
    val occurredAt: Instant,
    val email: String?,
    val privateEmail: Boolean?,
)

internal class InvalidAppleNotificationException : RuntimeException("Apple account notification is invalid.")

/** Returns Apple's JWK set. A key-id miss asks the source to refresh once. */
internal fun interface AppleJwksSource {
    fun get(refresh: Boolean): JWKSet
}

internal class AppleNotificationVerifier(
    private val primaryAppId: String,
    private val keys: AppleJwksSource,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun verify(payload: String): VerifiedAppleAccountEvent {
        if (primaryAppId.isBlank() || payload.length !in 64..32_768) throw InvalidAppleNotificationException()
        val jwt = try {
            SignedJWT.parse(payload)
        } catch (_: Exception) {
            throw InvalidAppleNotificationException()
        }
        if (jwt.header.algorithm != JWSAlgorithm.RS256) throw InvalidAppleNotificationException()
        val keyId = jwt.header.keyID?.takeIf(String::isNotBlank) ?: throw InvalidAppleNotificationException()
        val key = findKey(keys.get(false), keyId) ?: findKey(keys.get(true), keyId)
            ?: throw InvalidAppleNotificationException()
        try {
            if (!jwt.verify(RSASSAVerifier(key.toRSAPublicKey()))) throw InvalidAppleNotificationException()
        } catch (_: Exception) {
            throw InvalidAppleNotificationException()
        }

        val claims = try { jwt.jwtClaimsSet } catch (_: Exception) { throw InvalidAppleNotificationException() }
        val now = clock.instant()
        val issuedAt = claims.issueTime?.toInstant() ?: throw InvalidAppleNotificationException()
        if (claims.issuer != APPLE_ISSUER || claims.audience != listOf(primaryAppId) ||
            issuedAt.isAfter(now.plusSeconds(MAX_CLOCK_SKEW_SECONDS)) ||
            issuedAt.isBefore(now.minusSeconds(MAX_JWS_AGE_SECONDS))
        ) throw InvalidAppleNotificationException()
        val notificationId = claims.jwtid?.takeIf { it.isNotBlank() && it.length <= 255 }
            ?: throw InvalidAppleNotificationException()
        val events = try { claims.getJSONObjectClaim("events") } catch (_: Exception) { null }
            ?: throw InvalidAppleNotificationException()
        val type = (events["type"] as? String)?.takeIf(String::isNotBlank) ?: throw InvalidAppleNotificationException()
        val subject = (events["sub"] as? String)?.takeIf { it.isNotBlank() && it.length <= 255 }
            ?: throw InvalidAppleNotificationException()
        val occurredAt = try {
            when (val value = events["event_time"]) {
                is Number -> Instant.ofEpochSecond(value.toLong())
                else -> throw InvalidAppleNotificationException()
            }
        } catch (_: Exception) { throw InvalidAppleNotificationException() }
        if (occurredAt.isAfter(now.plusSeconds(MAX_CLOCK_SKEW_SECONDS))) throw InvalidAppleNotificationException()
        val email = (events["email"] as? String)?.takeIf(String::isNotBlank)
        val privateEmail = when (events["is_private_email"]) {
            "true", true -> true
            "false", false -> false
            null -> null
            else -> throw InvalidAppleNotificationException()
        }
        return VerifiedAppleAccountEvent(
            notificationId = notificationId,
            primaryAppId = primaryAppId,
            subject = subject,
            type = AppleAccountEventType.fromWire(type),
            issuedAt = issuedAt,
            occurredAt = occurredAt,
            email = email,
            privateEmail = privateEmail,
        )
    }

    private fun findKey(set: JWKSet, keyId: String): RSAKey? =
        set.keys.firstOrNull { it.keyID == keyId && it is RSAKey } as? RSAKey

    private companion object {
        const val APPLE_ISSUER = "https://appleid.apple.com"
        const val MAX_CLOCK_SKEW_SECONDS = 300L
        // Apple's Sign in with Apple notification guide does not publish a retry window.
        // Keep durable JTI receipts without pruning so bounded-age replays remain idempotent.
        const val MAX_JWS_AGE_SECONDS = 30L * 24 * 60 * 60
    }
}
