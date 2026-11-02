package backend.yappplus.auth.apple

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

class AppleNotificationVerifierTest : FunSpec({
    val now = Instant.parse("2026-11-02T00:00:00Z")
    val key = RSAKeyGenerator(2048).keyID("apple-key").generate()
    val publicKeys = JWKSet(key.toPublicJWK())
    val verifier = AppleNotificationVerifier("org.yapp.yappplus", AppleJwksSource { publicKeys }, Clock.fixed(now, ZoneOffset.UTC))

    test("Apple 서명과 계정 변경 필드를 확인한 뒤 동의 철회 이벤트를 반환한다") {
        val event = verifier.verify(signedEvent(key, now))

        event.notificationId shouldBe "event-1"
        event.primaryAppId shouldBe "org.yapp.yappplus"
        event.subject shouldBe "apple-subject"
        event.type shouldBe AppleAccountEventType.CONSENT_REVOKED
        event.occurredAt shouldBe now.minusSeconds(30)
    }

    test("다른 키로 서명된 payload를 거부한다") {
        val otherKey = RSAKeyGenerator(2048).keyID("apple-key").generate()

        shouldThrow<InvalidAppleNotificationException> {
            verifier.verify(signedEvent(otherKey, now))
        }
    }

    test("다른 primary App ID audience와 미래 이벤트를 거부한다") {
        shouldThrow<InvalidAppleNotificationException> {
            verifier.verify(signedEvent(key, now, audience = "another.app"))
        }
        shouldThrow<InvalidAppleNotificationException> {
            verifier.verify(signedEvent(key, now, eventTime = now.plusSeconds(301)))
        }
    }

    test("30일을 넘긴 서명 시각의 최초 JWS도 거부한다") {
        shouldThrow<InvalidAppleNotificationException> {
            verifier.verify(signedEvent(key, now, issuedAt = now.minusSeconds(30L * 24 * 60 * 60 + 1)))
        }
    }

    test("알 수 없는 Key ID는 공개키를 갱신해 검증한다") {
        var refreshes = 0
        val rotating = AppleNotificationVerifier(
            "org.yapp.yappplus",
            AppleJwksSource { refresh ->
                if (refresh) {
                    refreshes++
                    publicKeys
                } else {
                    JWKSet()
                }
            },
            Clock.fixed(now, ZoneOffset.UTC),
        )

        rotating.verify(signedEvent(key, now)).type shouldBe AppleAccountEventType.CONSENT_REVOKED
        refreshes shouldBe 1
    }

    test("미지원 이벤트도 서명과 대상 확인 후에만 분류한다") {
        verifier.verify(signedEvent(key, now, type = "new-event")).type shouldBe null
    }
})

private fun signedEvent(
    key: RSAKey,
    now: Instant,
    audience: String = "org.yapp.yappplus",
    eventTime: Instant = now.minusSeconds(30),
    issuedAt: Instant = now,
    type: String = "consent-revoked",
): String {
    val claims = JWTClaimsSet.Builder()
        .issuer("https://appleid.apple.com")
        .audience(audience)
        .issueTime(Date.from(issuedAt))
        .jwtID("event-1")
        .claim("events", mapOf("type" to type, "sub" to "apple-subject", "event_time" to eventTime.epochSecond))
        .build()
    val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
    jwt.sign(RSASSASigner(key.toPrivateKey()))
    return jwt.serialize()
}
