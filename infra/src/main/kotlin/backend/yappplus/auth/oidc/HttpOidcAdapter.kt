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
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.persistence.OidcStateStore
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.user.OidcProvider
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSVerifier
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64

@Component
internal class HttpOidcAdapter(
    private val stateStore: OidcStateStore,
    private val tokenGenerator: RandomTokenGenerator,
    private val oidcProperties: OidcProperties,
    private val objectMapper: ObjectMapper,
) : OidcPort {
    private val httpClient: HttpClient = HttpClient.newHttpClient()

    override fun verifyNative(credential: NativeOidcCredential): OidcIdentity {
        requireEnabled()
        val token = when (credential.provider) {
            OidcProvider.KAKAO -> credential.idToken
            OidcProvider.APPLE -> exchangeAppleCodeIfPresent(credential)
            OidcProvider.GOOGLE -> credential.idToken
        }
        val expectedAudience = when (credential.provider) {
            OidcProvider.KAKAO -> oidcProperties.kakao.nativeAppKey
            OidcProvider.APPLE -> oidcProperties.apple.iosClientId
            OidcProvider.GOOGLE -> oidcProperties.google.webClientId
        }
        val identity = verifyIdToken(credential.provider, token, sha256(credential.rawNonce), null, expectedAudience)
        consumeCredential(token, credential.provider)
        return identity
    }

    override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization {
        requireEnabled()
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
        val attempt = stateStore.consumeAuthorizationAttempt(
            stateHash = sha256(callback.state),
            provider = callback.provider,
            now = Instant.now(),
        )

        val token = when (callback.provider) {
            OidcProvider.KAKAO -> exchangeKakaoCode(callback.code, attempt.pkceVerifier)
            OidcProvider.APPLE -> exchangeAppleCode(callback.code, attempt.clientType)
            OidcProvider.GOOGLE -> exchangeGoogleCode(callback.code, attempt.pkceVerifier)
        }
        val expectedAudience = when (callback.provider) {
            OidcProvider.KAKAO -> oidcProperties.kakao.restApiKey
            OidcProvider.APPLE -> clientId(OidcProvider.APPLE, attempt.clientType)
            OidcProvider.GOOGLE -> oidcProperties.google.webClientId
        }
        val identity = verifyIdToken(callback.provider, token, attempt.expectedNonce, callback.idToken, expectedAudience)

        val handoffCode = if (attempt.clientType == ClientType.ANDROID) {
            createHandoff(identity)
        } else {
            null
        }
        return BrowserAuthentication(identity, attempt.clientType, handoffCode)
    }

    override fun consumeMobileHandoff(code: String): OidcIdentity =
        stateStore.consumeMobileHandoff(sha256(code), Instant.now())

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

    private fun exchangeAppleCode(code: String, clientType: ClientType): String {
        val clientId = clientId(OidcProvider.APPLE, clientType)
        return postForm(
            URI.create("https://appleid.apple.com/auth/token"),
            linkedMapOf(
                "client_id" to clientId,
                "client_secret" to createAppleClientSecret(clientId),
                "code" to code,
                "grant_type" to "authorization_code",
                "redirect_uri" to oidcProperties.apple.redirectUri,
            ),
        ).requiredText("id_token")
    }

    private fun exchangeAppleCodeIfPresent(credential: NativeOidcCredential): String {
        val code = credential.authorizationCode ?: return credential.idToken
        return postForm(
            URI.create("https://appleid.apple.com/auth/token"),
            linkedMapOf(
                "client_id" to oidcProperties.apple.iosClientId,
                "client_secret" to createAppleClientSecret(oidcProperties.apple.iosClientId),
                "code" to code,
                "grant_type" to "authorization_code",
            ),
        ).requiredText("id_token")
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
        if (provider == OidcProvider.GOOGLE && signedJwt.header.algorithm != JWSAlgorithm.RS256) {
            throw OidcAuthenticationException("OIDC signing algorithm is invalid.")
        }
        if (provider == OidcProvider.APPLE && callbackIdToken != null && callbackIdToken != token) {
            verifyIdToken(provider, callbackIdToken, expectedNonce, null, expectedAudience)
        }
        val jwkJson = httpGet(when (provider) {
            OidcProvider.KAKAO -> "https://kauth.kakao.com/.well-known/jwks.json"
            OidcProvider.APPLE -> "https://appleid.apple.com/auth/keys"
            OidcProvider.GOOGLE -> "https://www.googleapis.com/oauth2/v3/certs"
        })
        val key = JWKSet.parse(jwkJson).keys.firstOrNull { it.keyID == signedJwt.header.keyID } as? RSAKey
            ?: throw OidcAuthenticationException("OIDC signing key is not found.")
        val verifier: JWSVerifier = RSASSAVerifier(key.toRSAPublicKey())
        if (!signedJwt.verify(verifier)) throw OidcAuthenticationException("OIDC signature is invalid.")
        val subject = claims.subject ?: throw OidcAuthenticationException("OIDC subject is missing.")
        return OidcIdentity(provider, subject, claims.getStringClaim("email"))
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

    private fun createAppleClientSecret(clientId: String): String {
        try {
            val privateKeyBytes = Base64.getDecoder().decode(oidcProperties.apple.privateKeyP8Base64)
            val privateKey = KeyFactory.getInstance("EC")
                .generatePrivate(PKCS8EncodedKeySpec(privateKeyBytes)) as ECPrivateKey
            val claims = JWTClaimsSet.Builder()
                .issuer(oidcProperties.apple.teamId)
                .subject(clientId)
                .audience("https://appleid.apple.com")
                .expirationTime(java.util.Date.from(Instant.now().plusSeconds(300)))
                .issueTime(java.util.Date.from(Instant.now()))
                .build()
            val signed = SignedJWT(
                com.nimbusds.jose.JWSHeader.Builder(JWSAlgorithm.ES256)
                    .keyID(oidcProperties.apple.keyId)
                    .type(com.nimbusds.jose.JOSEObjectType.JWT)
                    .build(),
                claims,
            )
            signed.sign(ECDSASigner(privateKey))
            return signed.serialize()
        } catch (exception: Exception) {
            throw OidcAuthenticationException("Apple client secret could not be generated.", exception)
        }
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
        return objectMapper.readTree(response.body())
    }

    private fun httpGet(url: String): String {
        val response = try {
            httpClient.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        } catch (exception: Exception) {
            throw OidcAuthenticationException("OIDC provider request failed.", exception)
        }
        if (response.statusCode() !in 200..299) throw OidcAuthenticationException("OIDC provider key request failed.")
        return response.body()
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

    private fun requireEnabled() {
        if (!oidcProperties.enabled) throw OidcAuthenticationException("OIDC login is disabled.")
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
