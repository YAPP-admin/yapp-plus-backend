package backend.yappplus.notification.crypto

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.DataKeySpec
import software.amazon.awssdk.services.kms.model.DecryptRequest
import software.amazon.awssdk.services.kms.model.GenerateDataKeyRequest
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

interface NotificationTokenProtector {
    fun encrypt(value: String): ByteArray
    fun decrypt(value: ByteArray): String
    fun digest(value: String): DigestPair
}

data class DigestPair(val current: String, val previous: String?)

/** KMS wraps a one-use AES data key; neither the token nor its data key is persisted in cleartext. */
@Component
class NotificationTokenCipher(
    @Value("\${yappplus.notification.kms-key-arn:}") private val kmsKeyArn: String,
    @Value("\${yappplus.notification.hmac-secret-arn:}") private val hmacSecretArn: String,
    @Value("\${yappplus.notification.previous-hmac-secret-arn:}") private val previousHmacSecretArn: String,
) : NotificationTokenProtector {
    private val kms by lazy { KmsClient.builder().region(Region.AP_NORTHEAST_2).build() }
    private val secrets by lazy { SecretsManagerClient.builder().region(Region.AP_NORTHEAST_2).build() }
    private val random = SecureRandom()

    override fun encrypt(value: String): ByteArray {
        check(kmsKeyArn.isNotBlank()) { "Notification encryption is not configured." }
        val key = kms.generateDataKey(GenerateDataKeyRequest.builder().keyId(kmsKeyArn).keySpec(DataKeySpec.AES_256).build())
        val clear = key.plaintext().asByteArray()
        try {
            val nonce = ByteArray(12).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(clear, "AES"), GCMParameterSpec(128, nonce))
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val wrapped = key.ciphertextBlob().asByteArray()
            return ByteBuffer.allocate(1 + 4 + wrapped.size + nonce.size + encrypted.size)
                .put(1.toByte()).putInt(wrapped.size).put(wrapped).put(nonce).put(encrypted).array()
        } finally {
            clear.fill(0)
        }
    }

    override fun decrypt(value: ByteArray): String {
        val data = ByteBuffer.wrap(value)
        require(data.get().toInt() == 1)
        val wrappedLength = data.int
        require(wrappedLength in 1..8192 && data.remaining() >= wrappedLength + 13)
        val wrapped = ByteArray(wrappedLength).also(data::get)
        val nonce = ByteArray(12).also(data::get)
        val encrypted = ByteArray(data.remaining()).also(data::get)
        val clear = kms.decrypt(DecryptRequest.builder().ciphertextBlob(SdkBytes.fromByteArray(wrapped)).build())
            .plaintext().asByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(clear, "AES"), GCMParameterSpec(128, nonce))
            return String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } finally {
            clear.fill(0)
        }
    }

    override fun digest(value: String): DigestPair {
        check(hmacSecretArn.isNotBlank()) { "Notification digest is not configured." }
        return DigestPair(hmac(value, hmacSecretArn), previousHmacSecretArn.takeIf(String::isNotBlank)?.let { hmac(value, it) })
    }

    private fun hmac(value: String, arn: String): String {
        val encoded = secrets.getSecretValue(GetSecretValueRequest.builder().secretId(arn).build()).secretString()
        val key = Base64.getDecoder().decode(encoded)
        require(key.size == 32) { "Notification digest key is invalid." }
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        } finally {
            key.fill(0)
        }
    }
}
