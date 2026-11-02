package backend.yappplus.auth.oidc

import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.persistence.OidcAuthorizationAttempt
import backend.yappplus.auth.persistence.OidcStateStore
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.user.OidcProvider
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

private const val WEB_CLIENT_ID = "fixture-web-client-id"
private const val IOS_CLIENT_ID = "fixture-ios-client-id"
private const val RAW_NONCE = "fixture-raw-nonce"

internal class GoogleNativeOidcVerificationTest : FunSpec({
    test("Web Client ID와 원본 nonce 해시가 일치하는 Google ID Token을 수용한다") {
        GoogleJwksFixture().use { fixture ->
            val store = RecordingCredentialStore()
            val adapter = googleAdapter(store, fixture)
            val token = fixture.token()

            adapter.verifyNative(googleCredential(token)) shouldBe OidcIdentity(
                OidcProvider.GOOGLE,
                "fixture-google-subject",
                "fixture@example.test",
            )
            store.consumed.size shouldBe 1
            fixture.requests.get() shouldBe 1
        }
    }

    test("iOS Client ID 또는 다른 audience로 발급된 Google ID Token을 거부한다") {
        GoogleJwksFixture().use { fixture ->
            val adapter = googleAdapter(RecordingCredentialStore(), fixture)
            listOf(IOS_CLIENT_ID, "unrelated-client-id").forEach { audience ->
                shouldThrow<OidcAuthenticationException> {
                    adapter.verifyNative(googleCredential(fixture.token(audience = audience)))
                }.message shouldBe "OIDC audience is invalid."
            }
            fixture.requests.get() shouldBe 0
        }
    }

    test("issuer 또는 만료 시각이 올바르지 않은 Google ID Token을 거부한다") {
        GoogleJwksFixture().use { fixture ->
            val adapter = googleAdapter(RecordingCredentialStore(), fixture)
            shouldThrow<OidcAuthenticationException> {
                adapter.verifyNative(googleCredential(fixture.token(issuer = "https://unrelated.example.test")))
            }.message shouldBe "OIDC issuer is invalid."
            shouldThrow<OidcAuthenticationException> {
                adapter.verifyNative(googleCredential(fixture.token(expiresAt = Instant.now().minusSeconds(60))))
            }.message shouldBe "OIDC ID Token is expired."
            fixture.requests.get() shouldBe 0
        }
    }

    test("원본 nonce의 SHA-256 해시와 다른 nonce가 담긴 Google ID Token을 거부한다") {
        GoogleJwksFixture().use { fixture ->
            val adapter = googleAdapter(RecordingCredentialStore(), fixture)
            shouldThrow<OidcAuthenticationException> {
                adapter.verifyNative(googleCredential(fixture.token(nonce = RAW_NONCE)))
            }.message shouldBe "OIDC nonce is invalid."
            fixture.requests.get() shouldBe 0
        }
    }

    test("로컬 JWKS의 공개키와 서명이 일치하지 않는 Google ID Token을 거부한다") {
        GoogleJwksFixture().use { fixture ->
            val adapter = googleAdapter(RecordingCredentialStore(), fixture)
            val otherPrivateKey = rsaKeyPair().private as RSAPrivateKey
            shouldThrow<OidcAuthenticationException> {
                adapter.verifyNative(googleCredential(fixture.token(signingKey = otherPrivateKey)))
            }.message shouldBe "OIDC signature is invalid."
            fixture.requests.get() shouldBe 1
        }
    }

    test("한 번 소비한 Google ID Token의 재사용을 거부한다") {
        GoogleJwksFixture().use { fixture ->
            val store = RecordingCredentialStore()
            val adapter = googleAdapter(store, fixture)
            val credential = googleCredential(fixture.token())
            adapter.verifyNative(credential)

            shouldThrow<OidcAuthenticationException> {
                adapter.verifyNative(credential)
            }.message shouldBe "OIDC credential has already been used."
            store.consumed.size shouldBe 1
        }
    }
})

private fun googleAdapter(store: OidcStateStore, fixture: GoogleJwksFixture): HttpOidcAdapter = HttpOidcAdapter(
    store,
    object : RandomTokenGenerator {
        override fun generate(): String = error("사용하지 않음")
    },
    OidcProperties().apply { google.webClientId = WEB_CLIENT_ID },
    JsonMapper.builder().build(),
    fixture.fetcher,
)

private fun googleCredential(idToken: String): NativeOidcCredential = NativeOidcCredential(
    OidcProvider.GOOGLE,
    idToken,
    null,
    RAW_NONCE,
)

private class GoogleJwksFixture : AutoCloseable {
    private val keyPair = rsaKeyPair()
    val requests = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/jwks") { exchange ->
            requests.incrementAndGet()
            val publicKey = RSAKey.Builder(keyPair.public as RSAPublicKey).keyID("fixture-key").build()
            val body = JWKSet(publicKey).toString().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private val jwksUri = URI.create("http://127.0.0.1:${server.address.port}/jwks")
    val fetcher = OidcJwksFetcher { provider ->
        require(provider == OidcProvider.GOOGLE)
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(jwksUri).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        check(response.statusCode() == 200)
        response.body()
    }

    fun token(
        audience: String = WEB_CLIENT_ID,
        issuer: String = "https://accounts.google.com",
        expiresAt: Instant = Instant.now().plusSeconds(300),
        nonce: String = sha256(RAW_NONCE),
        signingKey: RSAPrivateKey = keyPair.private as RSAPrivateKey,
    ): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject("fixture-google-subject")
            .claim("email", "fixture@example.test")
            .claim("nonce", nonce)
            .expirationTime(Date.from(expiresAt))
            .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture-key").build(), claims).apply {
            sign(RSASSASigner(signingKey))
        }.serialize()
    }

    override fun close() = server.stop(0)
}

private fun rsaKeyPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

private class RecordingCredentialStore : OidcStateStore {
    val consumed = mutableSetOf<String>()

    override fun recordCredentialConsumption(fingerprint: String, provider: OidcProvider, expiresAt: Instant) {
        if (!consumed.add(fingerprint)) throw OidcAuthenticationException("OIDC credential has already been used.")
    }

    override fun createAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        clientType: ClientType,
        expectedNonce: String,
        pkceVerifier: String?,
        expiresAt: Instant,
    ) = error("사용하지 않음")

    override fun consumeAuthorizationAttempt(stateHash: String, provider: OidcProvider, now: Instant): OidcAuthorizationAttempt =
        error("사용하지 않음")

    override fun createMobileHandoff(codeHash: String, identity: OidcIdentity, expiresAt: Instant) = error("사용하지 않음")
    override fun consumeMobileHandoff(codeHash: String, now: Instant): OidcIdentity = error("사용하지 않음")
}
