package backend.yappplus.auth.oidc

import backend.yappplus.auth.application.BrowserAuthentication
import backend.yappplus.auth.application.BrowserAuthorization
import backend.yappplus.auth.application.BrowserCallback
import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.apple.AppleClientSecretSigner
import backend.yappplus.auth.apple.AppleCredentialPersistence
import backend.yappplus.auth.apple.AppleIdentityBlockedException
import backend.yappplus.auth.application.AppleLifecycleUnavailableException
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.persistence.OidcStateStore
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.user.OidcProvider
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSVerifier
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Component
internal class HttpOidcAdapter(
    private val stateStore: OidcStateStore,
    private val tokenGenerator: RandomTokenGenerator,
    private val oidcProperties: OidcProperties,
    private val objectMapper: ObjectMapper,
    private val jwksFetcher: OidcJwksFetcher,
    private val appleCredentials: AppleCredentialPersistence? = null,
    private val appleSigner: AppleClientSecretSigner? = null,
) : OidcPort {
    private val httpClient: HttpClient = HttpClient.newHttpClient()

    override fun verifyNative(credential: NativeOidcCredential): OidcIdentity {
        requireEnabled(credential.provider)
        val appleExchange = if (credential.provider == OidcProvider.APPLE) {
            exchangeAppleCode(credential.authorizationCode ?: throw OidcAuthenticationException("Apple authorization code is required."), null)
        } else null
        val token = when (credential.provider) {
            OidcProvider.KAKAO, OidcProvider.GOOGLE -> credential.idToken
            OidcProvider.APPLE -> requireNotNull(appleExchange).idToken
        }
        val expectedAudience = when (credential.provider) {
            OidcProvider.KAKAO -> oidcProperties.kakao.nativeAppKey
            OidcProvider.APPLE -> oidcProperties.apple.iosClientId
            OidcProvider.GOOGLE -> oidcProperties.google.webClientId
        }
        val identity = verifyIdToken(credential.provider, token, sha256(credential.rawNonce), credential.idToken.takeIf { credential.provider == OidcProvider.APPLE }, expectedAudience)
        consumeCredential(token, credential.provider)
        return stageAppleCredential(identity, appleExchange, expectedAudience)
    }

    override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization {
        requireBrowserEnabled(provider)
        val state = tokenGenerator.generate()
        val rawNonce = tokenGenerator.generate()
        val providerNonce = sha256(rawNonce)
        val codeVerifier = if (provider != OidcProvider.APPLE) tokenGenerator.generate() else null
        stateStore.createAuthorizationAttempt(
            stateHash = sha256(state),
            provider = provider,
            clientType = clientType,
            expectedNonce = providerNonce,
            pkceVerifier = codeVerifier,
            expiresAt = Instant.now().plusSeconds(oidcProperties.authorizationAttemptTtlSeconds),
        )

        val query = linkedMapOf(
            "client_id" to clientId(provider, clientType),
            "redirect_uri" to redirectUri(provider),
            "response_type" to if (provider == OidcProvider.APPLE) "code id_token" else "code",
            "state" to state,
            "nonce" to providerNonce,
        )
        if (provider != OidcProvider.APPLE) {
            query["scope"] = if (provider == OidcProvider.GOOGLE) "openid email" else "openid"
            query["code_challenge"] = codeVerifier!!.toCodeChallenge()
            query["code_challenge_method"] = "S256"
        } else {
            query["response_mode"] = "form_post"
            query["scope"] = "name email"
        }
        val endpoint = when (provider) {
            OidcProvider.KAKAO -> "https://kauth.kakao.com/oauth/authorize"
            OidcProvider.APPLE -> "https://appleid.apple.com/auth/authorize"
            OidcProvider.GOOGLE -> "https://accounts.google.com/o/oauth2/v2/auth"
        }
        return BrowserAuthorization(
            redirectUri = URI.create(endpoint + "?" + query.toQueryString()),
            state = state,
        )
    }

    override fun completeBrowser(callback: BrowserCallback): BrowserAuthentication {
        requireBrowserEnabled(callback.provider)
        val attempt = stateStore.consumeAuthorizationAttempt(
            stateHash = sha256(callback.state),
            provider = callback.provider,
            now = Instant.now(),
        )

        val appleExchange = if (callback.provider == OidcProvider.APPLE) exchangeAppleCode(callback.code, attempt.clientType) else null
        val token = when (callback.provider) {
            OidcProvider.KAKAO -> exchangeKakaoCode(callback.code, attempt.pkceVerifier)
            OidcProvider.APPLE -> requireNotNull(appleExchange).idToken
            OidcProvider.GOOGLE -> exchangeGoogleCode(callback.code, attempt.pkceVerifier)
        }
        val expectedAudience = when (callback.provider) {
            OidcProvider.KAKAO -> oidcProperties.kakao.restApiKey
            OidcProvider.APPLE -> clientId(OidcProvider.APPLE, attempt.clientType)
            OidcProvider.GOOGLE -> oidcProperties.google.webClientId
        }
        val identity = stageAppleCredential(
            verifyIdToken(callback.provider, token, attempt.expectedNonce, callback.idToken, expectedAudience),
            appleExchange, expectedAudience,
        )

        val handoffCode = if (attempt.clientType == ClientType.ANDROID) {
            createHandoff(identity)
        } else {
            null
        }
        return BrowserAuthentication(identity, attempt.clientType, handoffCode)
    }

    override fun consumeMobileHandoff(code: String): OidcIdentity =
        stateStore.consumeMobileHandoff(sha256(code), Instant.now()).also { identity ->
            if (identity.provider == OidcProvider.APPLE) requireBrowserEnabled(OidcProvider.APPLE)
        }

    private fun exchangeKakaoCode(code: String, codeVerifier: String?): String =
        postForm(
            URI.create("https://kauth.kakao.com/oauth/token"),
            linkedMapOf(
                "grant_type" to "authorization_code",
                "client_id" to oidcProperties.kakao.restApiKey,
                "client_secret" to oidcProperties.kakao.clientSecret,
                "redirect_uri" to oidcProperties.kakao.redirectUri,
                "code" to code,
                "code_verifier" to codeVerifier.orEmpty(),
            ),
        ).requiredText("id_token")

    private fun exchangeGoogleCode(code: String, codeVerifier: String?): String =
        postForm(
            URI.create("https://oauth2.googleapis.com/token"),
            linkedMapOf(
                "grant_type" to "authorization_code",
                "client_id" to oidcProperties.google.webClientId,
                "client_secret" to oidcProperties.google.webClientSecret,
                "redirect_uri" to oidcProperties.google.redirectUri,
                "code" to code,
                "code_verifier" to (codeVerifier ?: throw OidcAuthenticationException("OIDC PKCE verifier is missing.")),
            ),
        ).requiredText("id_token")

    private data class AppleExchange(val idToken: String, val refreshToken: String?)

    private fun exchangeAppleCode(code: String, clientType: ClientType?): AppleExchange {
        val clientId = clientType?.let { clientId(OidcProvider.APPLE, it) } ?: oidcProperties.apple.iosClientId
        val values = linkedMapOf(
            "client_id" to clientId,
            "client_secret" to try {
                (appleSigner ?: throw AppleLifecycleUnavailableException()).sign(clientId)
            } catch (_: Exception) { throw AppleLifecycleUnavailableException() },
            "code" to code,
            "grant_type" to "authorization_code",
        )
        if (clientType != null) values["redirect_uri"] = oidcProperties.apple.redirectUri
        val response = postForm(
            URI.create("https://appleid.apple.com/auth/token"),
            values,
        )
        return AppleExchange(response.requiredText("id_token"), response.get("refresh_token")?.asText()?.takeIf(String::isNotBlank))
    }

    private fun stageAppleCredential(identity: OidcIdentity, exchange: AppleExchange?, clientId: String): OidcIdentity {
        if (exchange == null) return identity
        val refresh = exchange.refreshToken ?: return identity
        val issuedAt = identity.verifiedTokenIssuedAt ?: throw OidcAuthenticationException("Apple token issue time is missing.")
        val attemptId = UUID.randomUUID()
        try {
            (appleCredentials ?: throw AppleLifecycleUnavailableException())
                .stage(attemptId, oidcProperties.apple.iosClientId, identity.subject, clientId, issuedAt, refresh, Instant.now().plusSeconds(600))
        } catch (_: AppleIdentityBlockedException) {
            throw OidcAuthenticationException("Apple identity is unavailable.")
        } catch (_: Exception) {
            throw AppleLifecycleUnavailableException()
        }
        return identity.copy(appleAttemptId = attemptId)
    }

    private fun verifyIdToken(
        provider: OidcProvider,
        token: String,
        expectedNonce: String,
        callbackIdToken: String?,
        expectedAudience: String,
    ): OidcIdentity {
        val signedJwt = try {
            SignedJWT.parse(token)
        } catch (exception: Exception) {
            throw OidcAuthenticationException("OIDC ID Token is not a JWT.", exception)
        }
        val claims = signedJwt.jwtClaimsSet
        val validIssuers = when (provider) {
            OidcProvider.KAKAO -> setOf("https://kauth.kakao.com")
            OidcProvider.APPLE -> setOf("https://appleid.apple.com")
            OidcProvider.GOOGLE -> setOf("https://accounts.google.com", "accounts.google.com")
        }
        if (claims.issuer !in validIssuers) throw OidcAuthenticationException("OIDC issuer is invalid.")
        if (expectedAudience.isBlank() || !claims.audience.contains(expectedAudience)) {
            throw OidcAuthenticationException("OIDC audience is invalid.")
        }
        if (claims.expirationTime == null || !claims.expirationTime.toInstant().isAfter(Instant.now())) {
            throw OidcAuthenticationException("OIDC ID Token is expired.")
        }
        if (claims.getStringClaim("nonce") != expectedNonce) throw OidcAuthenticationException("OIDC nonce is invalid.")
        if (provider in setOf(OidcProvider.GOOGLE, OidcProvider.APPLE) && signedJwt.header.algorithm != JWSAlgorithm.RS256) {
            throw OidcAuthenticationException("OIDC signing algorithm is invalid.")
        }
        val callbackIdentity = if (provider == OidcProvider.APPLE && callbackIdToken != null && callbackIdToken != token) {
            verifyIdToken(provider, callbackIdToken, expectedNonce, null, expectedAudience)
        } else null
        val jwkJson = jwksFetcher.fetch(provider)
        val key = JWKSet.parse(jwkJson).keys.firstOrNull { it.keyID == signedJwt.header.keyID } as? RSAKey
            ?: throw OidcAuthenticationException("OIDC signing key is not found.")
        val verifier: JWSVerifier = RSASSAVerifier(key.toRSAPublicKey())
        if (!signedJwt.verify(verifier)) throw OidcAuthenticationException("OIDC signature is invalid.")
        val subject = claims.subject ?: throw OidcAuthenticationException("OIDC subject is missing.")
        if (callbackIdentity != null && callbackIdentity.subject != subject) {
            throw OidcAuthenticationException("Apple callback identity does not match code exchange.")
        }
        val appleIssuedAt = if (provider == OidcProvider.APPLE) {
            claims.issueTime?.toInstant()?.takeIf { !it.isAfter(Instant.now().plusSeconds(300)) }
                ?: throw OidcAuthenticationException("Apple token issue time is invalid.")
        } else null
        return OidcIdentity(provider, subject, claims.getStringClaim("email"), verifiedTokenIssuedAt = appleIssuedAt)
    }

    private fun consumeCredential(token: String, provider: OidcProvider) {
        stateStore.recordCredentialConsumption(
            fingerprint = sha256(token),
            provider = provider,
            expiresAt = Instant.now().plusSeconds(3_600),
        )
    }

    private fun createHandoff(identity: OidcIdentity): String {
        val code = tokenGenerator.generate()
        stateStore.createMobileHandoff(
            codeHash = sha256(code),
            identity = identity,
            expiresAt = Instant.now().plusSeconds(oidcProperties.mobileHandoffTtlSeconds),
        )
        return code
    }

    private fun postForm(uri: URI, values: Map<String, String>): tools.jackson.databind.JsonNode {
        val request = HttpRequest.newBuilder(uri)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(values.toQueryString()))
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (exception: Exception) {
            throw OidcAuthenticationException("OIDC provider request failed.", exception)
        }
        if (response.statusCode() !in 200..299) throw OidcAuthenticationException("OIDC provider rejected the request.")
        return try { objectMapper.readTree(response.body()) }
            catch (_: Exception) { throw OidcAuthenticationException("OIDC provider response is invalid.") }
    }

    private fun clientId(provider: OidcProvider, clientType: ClientType): String = when (provider) {
        OidcProvider.KAKAO -> oidcProperties.kakao.restApiKey
        OidcProvider.APPLE -> if (clientType == ClientType.ANDROID || clientType == ClientType.WEB) {
            oidcProperties.apple.serviceId
        } else {
            oidcProperties.apple.iosClientId
        }
        OidcProvider.GOOGLE -> oidcProperties.google.webClientId
    }

    private fun redirectUri(provider: OidcProvider): String = when (provider) {
        OidcProvider.KAKAO -> oidcProperties.kakao.redirectUri
        OidcProvider.APPLE -> oidcProperties.apple.redirectUri
        OidcProvider.GOOGLE -> oidcProperties.google.redirectUri
    }

    private fun requireEnabled(provider: OidcProvider) {
        if (!oidcProperties.enabled) throw OidcAuthenticationException("OIDC login is disabled.")
        if (provider == OidcProvider.APPLE && !oidcProperties.apple.enabled) throw OidcAuthenticationException("Apple login is disabled.")
    }

    private fun requireBrowserEnabled(provider: OidcProvider) {
        requireEnabled(provider)
        if (provider == OidcProvider.APPLE && !oidcProperties.apple.browserEnabled) throw AppleLifecycleUnavailableException()
    }
}

private fun Map<String, String>.toQueryString(): String = entries.joinToString("&") {
    "${it.key.urlEncode()}=${it.value.urlEncode()}"
}

private fun String.urlEncode(): String = URLEncoder.encode(this, StandardCharsets.UTF_8)

private fun String.toCodeChallenge(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(toByteArray(StandardCharsets.UTF_8)))

private fun tools.jackson.databind.JsonNode.requiredText(field: String): String =
    path(field).stringValue("").takeIf { it.isNotBlank() }
        ?: throw OidcAuthenticationException("OIDC response is missing $field.")
