package backend.yappplus.auth.apple

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.util.Date

internal sealed interface AppleRevokeResult {
    data object Succeeded : AppleRevokeResult
    data class Retry(val reason: String) : AppleRevokeResult
    data class Terminal(val reason: String) : AppleRevokeResult
}

internal fun interface AppleTokenRevoker {
    fun revoke(clientId: String, refreshToken: String): AppleRevokeResult
}

internal class AppleClientSecretSigner(
    private val teamId: String,
    private val keyId: String,
    private val keyProvider: ApplePrivateKeyProvider,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun sign(clientId: String): String {
        if (teamId.isBlank() || keyId.isBlank() || clientId.isBlank()) throw AppleSigningKeyUnavailableException()
        val now = clock.instant()
        val jwt = SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId).type(JOSEObjectType.JWT).build(),
            JWTClaimsSet.Builder()
                .issuer(teamId)
                .subject(clientId)
                .audience("https://appleid.apple.com")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build(),
        )
        try {
            jwt.sign(ECDSASigner(keyProvider.get()))
        } catch (exception: Exception) {
            throw AppleSigningKeyUnavailableException(exception)
        }
        return jwt.serialize()
    }
}

/** Apple returns 200 even when a token was already invalidated. Never includes response bodies in errors. */
internal class HttpAppleTokenRevoker(
    private val signer: AppleClientSecretSigner,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
) : AppleTokenRevoker {
    override fun revoke(clientId: String, refreshToken: String): AppleRevokeResult {
        if (clientId.isBlank() || refreshToken.isBlank()) return AppleRevokeResult.Terminal("missing_credential")
        val secret = try {
            signer.sign(clientId)
        } catch (_: Exception) {
            return AppleRevokeResult.Retry("signing_unavailable")
        }
        val body = mapOf(
            "client_id" to clientId,
            "client_secret" to secret,
            "token" to refreshToken,
            "token_type_hint" to "refresh_token",
        ).entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }
        val request = HttpRequest.newBuilder(URI.create("https://appleid.apple.com/auth/revoke"))
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val response = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (_: Exception) {
            return AppleRevokeResult.Retry("provider_unavailable")
        }
        return classifyRevokeResponse(response.statusCode(), response.body())
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
}

/** A 400 can reflect repairable signing or client configuration; never mark it revoked. */
internal fun classifyRevokeResponse(status: Int, body: String): AppleRevokeResult {
    if (status == 200) return AppleRevokeResult.Succeeded
    if (status == 429 || status >= 500) return AppleRevokeResult.Retry("provider_$status")
    if (status != 400) return AppleRevokeResult.Retry("provider_$status")
    val error = try { JsonMapper.builder().build().readTree(body.take(2_048)).get("error")?.asText() }
        catch (_: Exception) { null }
    val documented = setOf("invalid_request", "invalid_client", "invalid_grant", "unauthorized_client", "unsupported_grant_type", "invalid_scope")
    return AppleRevokeResult.Retry(if (error in documented) "apple_$error" else "provider_400_unclassified")
}
