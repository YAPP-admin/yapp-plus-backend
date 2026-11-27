package backend.yappplus.afterparty.crypto

import backend.yappplus.afterparty.SettlementAccount
import backend.yappplus.afterparty.application.SettlementAccountCipherPort
import backend.yappplus.afterparty.application.SettlementAccountScope
import backend.yappplus.afterparty.application.SettlementUnavailableException
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.DataKeySpec
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Separate purpose and ownership binding. No live key is accessed while constructing the application. */
@Component
class SettlementAccountCipher(@Value("\${yappplus.notification.kms-key-arn:}") private val keyArn: String, private val providedKms: KmsClient? = null) : SettlementAccountCipherPort {
    private val kms by lazy { providedKms ?: KmsClient.builder().region(Region.AP_NORTHEAST_2).build() }
    private val random = SecureRandom()
    override fun encrypt(account: SettlementAccount, scope: SettlementAccountScope): ByteArray = guarded {
        check(keyArn.isNotBlank())
        val generated = kms.generateDataKey(software.amazon.awssdk.services.kms.model.GenerateDataKeyRequest.builder().keyId(keyArn).keySpec(DataKeySpec.AES_256).encryptionContext(context(scope)).build())
        val clear = generated.plaintext().asByteArray()
        try {
            val nonce = ByteArray(12).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(clear,"AES"),GCMParameterSpec(128,nonce)); cipher.updateAAD(aad(scope))
            val number = account.number.toByteArray(Charsets.UTF_8)
            val holder = account.holder.toByteArray(Charsets.UTF_8)
            val raw = ByteBuffer.allocate(4+number.size+holder.size).putInt(number.size).put(number).put(holder).array()
            val encrypted = try { cipher.doFinal(raw) } finally { raw.fill(0); number.fill(0); holder.fill(0) }
            val wrapped = generated.ciphertextBlob().asByteArray()
            ByteBuffer.allocate(1+4+wrapped.size+12+encrypted.size).put(1).putInt(wrapped.size).put(wrapped).put(nonce).put(encrypted).array()
        } finally { clear.fill(0) }
    }
    override fun decrypt(encrypted: ByteArray, scope: SettlementAccountScope): SettlementAccount = guarded {
        check(keyArn.isNotBlank())
        val data = ByteBuffer.wrap(encrypted); require(data.get() == 1.toByte())
        val length = data.int; require(length in 1..8192 && data.remaining() >= length+28)
        val wrapped = ByteArray(length).also(data::get); val nonce = ByteArray(12).also(data::get)
        val ciphertext = ByteArray(data.remaining()).also(data::get)
        val clear = kms.decrypt(software.amazon.awssdk.services.kms.model.DecryptRequest.builder().keyId(keyArn).ciphertextBlob(SdkBytes.fromByteArray(wrapped)).encryptionContext(context(scope)).build()).plaintext().asByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(clear,"AES"),GCMParameterSpec(128,nonce)); cipher.updateAAD(aad(scope))
            val raw = cipher.doFinal(ciphertext)
            try {
                val buffer = ByteBuffer.wrap(raw); val count = buffer.int; require(count in 1..50 && buffer.remaining() > count)
                val number = ByteArray(count).also(buffer::get); val holder = ByteArray(buffer.remaining()).also(buffer::get)
                try { SettlementAccount(String(number,Charsets.UTF_8),String(holder,Charsets.UTF_8)) }
                finally { number.fill(0); holder.fill(0) }
            } finally { raw.fill(0) }
        } finally { clear.fill(0) }
    }
    private fun context(scope: SettlementAccountScope) = mapOf("purpose" to "afterparty-settlement-account/v1", "owner" to scope.ownerUserId.toString(),"afterparty" to scope.afterpartyId.toString())
    private fun aad(scope: SettlementAccountScope) = "afterparty-settlement-account/v1|${scope.ownerUserId}|${scope.afterpartyId}".toByteArray(Charsets.UTF_8)
    private fun <T> guarded(block: () -> T): T = try { block() } catch (e: Exception) { throw SettlementUnavailableException(e) }
}
