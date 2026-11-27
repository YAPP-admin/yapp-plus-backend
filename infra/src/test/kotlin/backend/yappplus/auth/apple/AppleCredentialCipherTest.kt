package backend.yappplus.auth.apple

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.security.SecureRandom

class AppleCredentialCipherTest : FunSpec({
    test("Apple refresh token을 암호화하고 client ID와 subject가 같을 때만 복원한다") {
        val cipher = AppleCredentialCipher("test-kms-key", FixedDataKeys())
        val encrypted = cipher.encrypt("refresh-token-value", "org.yapp.yappplus", "apple-subject")

        String(encrypted, Charsets.UTF_8).contains("refresh-token-value") shouldBe false
        cipher.decrypt(encrypted, "org.yapp.yappplus", "apple-subject") shouldBe "refresh-token-value"
        shouldThrowAny { cipher.decrypt(encrypted, "another-client", "apple-subject") }
        shouldThrowAny { cipher.decrypt(encrypted, "org.yapp.yappplus", "another-subject") }
    }

    test("변조된 암호문을 복원하지 않는다") {
        val cipher = AppleCredentialCipher("test-kms-key", FixedDataKeys())
        val encrypted = cipher.encrypt("refresh-token-value", "client", "subject")
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()

        shouldThrowAny { cipher.decrypt(encrypted, "client", "subject") }
    }
})

private class FixedDataKeys : AppleDataKeySource {
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)

    override fun generate(kmsKeyArn: String): AppleDataKey = AppleDataKey(key.copyOf(), byteArrayOf(1, 2, 3))
    override fun unwrap(wrapped: ByteArray): ByteArray = key.copyOf()
}
