package backend.yappplus.auth.apple

import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.DataKeySpec
import software.amazon.awssdk.services.kms.model.DecryptRequest
import software.amazon.awssdk.services.kms.model.GenerateDataKeyRequest
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class AppleDataKey(val clear: ByteArray, val wrapped: ByteArray)

internal interface AppleDataKeySource {
    fun generate(kmsKeyArn: String): AppleDataKey
    fun unwrap(wrapped: ByteArray): ByteArray
}

internal class KmsAppleDataKeySource(
    private val clientFactory: () -> KmsClient = { KmsClient.create() },
) : AppleDataKeySource {
    private val client by lazy(clientFactory)

    override fun generate(kmsKeyArn: String): AppleDataKey {
        val result = client.generateDataKey(
            GenerateDataKeyRequest.builder().keyId(kmsKeyArn).keySpec(DataKeySpec.AES_256).build(),
        )
        return AppleDataKey(result.plaintext().asByteArray(), result.ciphertextBlob().asByteArray())
    }

    override fun unwrap(wrapped: ByteArray): ByteArray = client.decrypt(
        DecryptRequest.builder().ciphertextBlob(SdkBytes.fromByteArray(wrapped)).build(),
    ).plaintext().asByteArray()
}

/** Versioned KMS-wrapped AES-GCM envelope; AAD binds a token to its Apple client and subject. */
internal class AppleCredentialCipher(
    private val kmsKeyArn: String,
    private val keys: AppleDataKeySource,
    private val random: SecureRandom = SecureRandom(),
) {
    fun encrypt(refreshToken: String, clientId: String, subject: String): ByteArray {
        require(refreshToken.isNotBlank() && clientId.isNotBlank() && subject.isNotBlank())
        check(kmsKeyArn.isNotBlank()) { "Apple credential encryption is unavailable." }
        val dataKey = keys.generate(kmsKeyArn)
        try {
            require(dataKey.clear.size == 32 && dataKey.wrapped.size in 1..8192)
            val nonce = ByteArray(12).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey.clear, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(binding(clientId, subject))
            val clear = refreshToken.toByteArray(Charsets.UTF_8)
            val encrypted = try {
                cipher.doFinal(clear)
            } finally {
                clear.fill(0)
            }
            return ByteBuffer.allocate(1 + 4 + dataKey.wrapped.size + nonce.size + encrypted.size)
                .put(1.toByte()).putInt(dataKey.wrapped.size).put(dataKey.wrapped).put(nonce).put(encrypted).array()
        } finally {
            dataKey.clear.fill(0)
        }
    }

    fun decrypt(envelope: ByteArray, clientId: String, subject: String): String {
        require(clientId.isNotBlank() && subject.isNotBlank())
        val buffer = ByteBuffer.wrap(envelope)
        require(buffer.remaining() >= 1 + 4 + 1 + 12 + 16 && buffer.get().toInt() == 1)
        val wrappedLength = buffer.int
        require(wrappedLength in 1..8192 && buffer.remaining() >= wrappedLength + 12 + 16)
        val wrapped = ByteArray(wrappedLength).also(buffer::get)
        val nonce = ByteArray(12).also(buffer::get)
        val ciphertext = ByteArray(buffer.remaining()).also(buffer::get)
        val clearKey = keys.unwrap(wrapped)
        try {
            require(clearKey.size == 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(clearKey, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(binding(clientId, subject))
            val clear = cipher.doFinal(ciphertext)
            return try {
                String(clear, Charsets.UTF_8)
            } finally {
                clear.fill(0)
            }
        } finally {
            clearKey.fill(0)
        }
    }

    private fun binding(clientId: String, subject: String): ByteArray =
        "apple-credential\u0000$clientId\u0000$subject".toByteArray(Charsets.UTF_8)
}
