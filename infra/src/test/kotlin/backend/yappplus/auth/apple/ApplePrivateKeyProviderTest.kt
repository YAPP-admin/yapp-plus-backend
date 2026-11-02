package backend.yappplus.auth.apple

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

class ApplePrivateKeyProviderTest : FunSpec({
    test("Apple 전용 요청에서 PEM 키를 읽고 캐시 기간에는 다시 조회하지 않는다") {
        val pem = testPem()
        var calls = 0
        val provider = ApplePrivateKeyProvider(
            "test-secret-arn",
            ApplePemSource { calls++; pem },
            Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC),
        )

        calls shouldBe 0
        val first = provider.get()
        provider.get() shouldBe first
        calls shouldBe 1
    }

    test("서명 키 조회나 PEM 형식 오류를 Apple 전용 오류로 변환한다") {
        val unavailable = ApplePrivateKeyProvider("test-secret-arn", ApplePemSource { throw IllegalStateException("provider down") })
        shouldThrow<AppleSigningKeyUnavailableException> { unavailable.get() }

        val malformed = ApplePrivateKeyProvider("test-secret-arn", ApplePemSource { "not a private key" })
        shouldThrow<AppleSigningKeyUnavailableException> { malformed.get() }
    }
})

private fun testPem(): String {
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val encoded = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
    return "-----BEGIN PRIVATE KEY-----\n$encoded\n-----END PRIVATE KEY-----"
}
