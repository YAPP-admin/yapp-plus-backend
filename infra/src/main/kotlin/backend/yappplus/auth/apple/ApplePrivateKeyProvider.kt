package backend.yappplus.auth.apple

import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.util.Base64

internal class AppleSigningKeyUnavailableException(cause: Throwable? = null) :
    RuntimeException("Apple signing key is unavailable.", cause)

internal fun interface ApplePemSource {
    fun read(secretArn: String): String
}

/** Fetches only on Apple requests; construction does not access AWS or parse a secret. */
internal class ApplePrivateKeyProvider(
    private val secretArn: String,
    private val source: ApplePemSource,
    private val clock: Clock = Clock.systemUTC(),
    private val cacheSeconds: Long = 300,
) {
    private data class Cached(val key: ECPrivateKey, val expiresAt: Instant)

    @Volatile
    private var cached: Cached? = null

    fun get(): ECPrivateKey {
        val now = clock.instant()
        cached?.takeIf { now.isBefore(it.expiresAt) }?.let { return it.key }
        return synchronized(this) {
            val refreshedAt = clock.instant()
            cached?.takeIf { refreshedAt.isBefore(it.expiresAt) }?.key ?: load(refreshedAt)
        }
    }

    private fun load(now: Instant): ECPrivateKey {
        if (secretArn.isBlank() || cacheSeconds !in 1..3600) throw AppleSigningKeyUnavailableException()
        val key = try {
            val pem = source.read(secretArn).trim()
            if (!pem.startsWith(PEM_BEGIN) || !pem.endsWith(PEM_END)) throw IllegalArgumentException()
            val encoded = pem.removePrefix(PEM_BEGIN).removeSuffix(PEM_END).filterNot(Char::isWhitespace)
            val der = Base64.getDecoder().decode(encoded)
            try {
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der)) as ECPrivateKey
            } finally {
                der.fill(0)
            }
        } catch (exception: Exception) {
            throw AppleSigningKeyUnavailableException(exception)
        }
        cached = Cached(key, now.plusSeconds(cacheSeconds))
        return key
    }

    private companion object {
        const val PEM_BEGIN = "-----BEGIN PRIVATE KEY-----"
        const val PEM_END = "-----END PRIVATE KEY-----"
    }
}

/** Uses the Lambda role's scoped GetSecretValue permission; never logs the SecretString. */
internal class SecretsManagerApplePemSource(
    private val clientFactory: () -> SecretsManagerClient = { SecretsManagerClient.create() },
) : ApplePemSource {
    private val client by lazy(clientFactory)

    override fun read(secretArn: String): String =
        client.getSecretValue(GetSecretValueRequest.builder().secretId(secretArn).build()).secretString()
            ?: throw AppleSigningKeyUnavailableException()
}
