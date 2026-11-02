package backend.yappplus.auth.apple

import com.nimbusds.jose.jwk.JWKSet
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal class ApplePublicKeysUnavailableException(cause: Throwable? = null) :
    RuntimeException("Apple public keys are unavailable.", cause)

internal fun interface AppleKeysFetcher {
    fun fetch(): String
}

/** Caches a successful JWKS response; a verifier may force refresh for an unknown key ID. */
internal class AppleJwksHttpSource(
    private val fetcher: AppleKeysFetcher = AppleKeysFetcher { fetchAppleKeys() },
    private val clock: Clock = Clock.systemUTC(),
    private val cacheSeconds: Long = 300,
) : AppleJwksSource {
    private data class Cached(val keys: JWKSet, val expiresAt: Instant)

    @Volatile
    private var cached: Cached? = null

    override fun get(refresh: Boolean): JWKSet {
        val now = clock.instant()
        if (!refresh) cached?.takeIf { now.isBefore(it.expiresAt) }?.let { return it.keys }
        return synchronized(this) {
            val current = clock.instant()
            if (!refresh) cached?.takeIf { current.isBefore(it.expiresAt) }?.keys?.let { return@synchronized it }
            if (cacheSeconds !in 1..3600) throw ApplePublicKeysUnavailableException()
            val keys = try {
                JWKSet.parse(fetcher.fetch()).also { if (it.keys.isEmpty()) throw IllegalArgumentException() }
            } catch (exception: Exception) {
                throw ApplePublicKeysUnavailableException(exception)
            }
            cached = Cached(keys, current.plusSeconds(cacheSeconds))
            keys
        }
    }
}

private fun fetchAppleKeys(): String {
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    val request = HttpRequest.newBuilder(URI.create("https://appleid.apple.com/auth/keys"))
        .timeout(Duration.ofSeconds(5)).GET().build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    if (response.statusCode() !in 200..299) throw ApplePublicKeysUnavailableException()
    return response.body()
}
