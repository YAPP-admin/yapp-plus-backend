package backend.yappplus.auth.oidc

import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.persistence.OidcAuthorizationAttempt
import backend.yappplus.auth.persistence.OidcStateStore
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.user.OidcProvider
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import tools.jackson.databind.json.JsonMapper
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

internal class HttpOidcAdapterTest : FunSpec({
    test("Google 웹 인증 요청은 공통 Web Client ID와 환경별 callback, state, nonce, PKCE를 포함한다") {
        val store = RecordingOidcStateStore()
        val properties = OidcProperties().apply {
            google.webClientId = "web-client-id"
            google.redirectUri = "https://api.example.test/api/auth/oidc/google/callback"
        }
        val values = listOf("raw-state", "raw-nonce", "code-verifier").iterator()
        val tokens = object : RandomTokenGenerator {
            override fun generate(): String = values.next()
        }
        val adapter = HttpOidcAdapter(store, tokens, properties, JsonMapper.builder().build(), OidcJwksFetcher { error("사용하지 않음") })

        val authorization = adapter.startBrowser(OidcProvider.GOOGLE, ClientType.WEB)
        val query = authorization.redirectUri.rawQuery.split('&').associate { parameter ->
            val (key, value) = parameter.split('=', limit = 2)
            key to URLDecoder.decode(value, StandardCharsets.UTF_8)
        }

        authorization.redirectUri.scheme shouldBe "https"
        authorization.redirectUri.host shouldBe "accounts.google.com"
        query["client_id"] shouldBe "web-client-id"
        query["redirect_uri"] shouldBe properties.google.redirectUri
        query["response_type"] shouldBe "code"
        query["scope"] shouldBe "openid email"
        query["state"] shouldBe "raw-state"
        query["nonce"] shouldBe sha256("raw-nonce")
        query["code_challenge_method"] shouldBe "S256"
        query["code_challenge"] shouldBe Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest("code-verifier".toByteArray(StandardCharsets.UTF_8)),
        )
        store.provider shouldBe OidcProvider.GOOGLE
        store.clientType shouldBe ClientType.WEB
        store.stateHash shouldBe sha256("raw-state")
        store.expectedNonce shouldBe sha256("raw-nonce")
        store.pkceVerifier shouldBe "code-verifier"
    }

    test("Kakao와 Apple 브라우저 인증 URL도 query parameter를 포함한다") {
        val properties = OidcProperties().apply {
            kakao.restApiKey = "kakao-client-id"
            kakao.redirectUri = "https://api.example.test/kakao/callback"
            apple.serviceId = "apple-service-id"
            apple.redirectUri = "https://api.example.test/apple/callback"
            apple.enabled = true
        }
        val tokens = object : RandomTokenGenerator {
            override fun generate(): String = "reusable-test-token"
        }
        val adapter = HttpOidcAdapter(RecordingOidcStateStore(), tokens, properties, JsonMapper.builder().build(), OidcJwksFetcher { error("사용하지 않음") })

        listOf(
            OidcProvider.KAKAO to "kauth.kakao.com",
            OidcProvider.APPLE to "appleid.apple.com",
        ).forEach { (provider, host) ->
            val uri = adapter.startBrowser(provider, ClientType.WEB).redirectUri
            uri.host shouldBe host
            check(uri.rawQuery?.contains("client_id=") == true) { "$provider client_id가 query에 없습니다." }
            check(uri.rawQuery?.contains("state=") == true) { "$provider state가 query에 없습니다." }
        }
    }
})

private class RecordingOidcStateStore : OidcStateStore {
    var stateHash: String? = null
    var provider: OidcProvider? = null
    var clientType: ClientType? = null
    var expectedNonce: String? = null
    var pkceVerifier: String? = null

    override fun createAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        clientType: ClientType,
        expectedNonce: String,
        pkceVerifier: String?,
        expiresAt: Instant,
    ) {
        this.stateHash = stateHash
        this.provider = provider
        this.clientType = clientType
        this.expectedNonce = expectedNonce
        this.pkceVerifier = pkceVerifier
    }

    override fun consumeAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        now: Instant,
    ): OidcAuthorizationAttempt = error("사용하지 않음")

    override fun createMobileHandoff(codeHash: String, identity: OidcIdentity, expiresAt: Instant) = error("사용하지 않음")
    override fun consumeMobileHandoff(codeHash: String, now: Instant): OidcIdentity = error("사용하지 않음")
    override fun recordCredentialConsumption(fingerprint: String, provider: OidcProvider, expiresAt: Instant) = error("사용하지 않음")
}
