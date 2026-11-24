package backend.yappplus.afterparty.crypto

import backend.yappplus.afterparty.SettlementAccount
import backend.yappplus.afterparty.application.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.*
import software.amazon.awssdk.core.SdkBytes
import java.lang.reflect.Proxy
import java.util.UUID

class SettlementAccountCipherTest:FunSpec({
    test("KMS목적과소유권을바인딩한실제AESGCM암호화가왕복하고원문을남기지않는다") {
        val fake=FakeKms()
        val cipher=SettlementAccountCipher("test-key",fake.client)
        val scope=SettlementAccountScope(1,2)
        val account=SettlementAccount("001-234","테스트예금주")
        val encrypted=cipher.encrypt(account,scope)
        cipher.decrypt(encrypted,scope) shouldBe account
        String(encrypted,Charsets.ISO_8859_1).contains("001-234") shouldBe false
        fake.contexts.first()["purpose"] shouldBe "afterparty-settlement-account/v1"
        fake.contexts.first()["owner"] shouldBe "1"
        fake.contexts.first()["afterparty"] shouldBe "2"
        shouldThrow<SettlementUnavailableException>{ cipher.decrypt(encrypted,SettlementAccountScope(9,2)) }
        shouldThrow<SettlementUnavailableException>{ cipher.decrypt(encrypted,SettlementAccountScope(1,9)) }
    }
    test("암호문변조의checkedAEAD예외와KMS실패를port예외로변환한다") {
        val fake=FakeKms()
        val cipher=SettlementAccountCipher("test-key",fake.client)
        val scope=SettlementAccountScope(1,2)
        val encrypted=cipher.encrypt(SettlementAccount("001","예금주"),scope)
        encrypted[encrypted.lastIndex]=(encrypted.last().toInt() xor 1).toByte()
        shouldThrow<SettlementUnavailableException>{ cipher.decrypt(encrypted,scope) }
        shouldThrow<SettlementUnavailableException>{ cipher.decrypt(byteArrayOf(1),scope) }
        fake.fail=true
        shouldThrow<SettlementUnavailableException>{ cipher.encrypt(SettlementAccount("001","예금주"),scope) }
    }
    test("설정없음은외부호출없이해당요청503계약으로실패한다") {
        val fake=FakeKms()
        val cipher=SettlementAccountCipher("",fake.client)
        shouldThrow<SettlementUnavailableException>{ cipher.encrypt(SettlementAccount("001","예금주"),SettlementAccountScope(1,2)) }
        fake.contexts.size shouldBe 0
    }
})
private class FakeKms {
    var fail=false
    val contexts=mutableListOf<Map<String,String>>()
    val records=mutableMapOf<String,Map<String,String>>()
    val clear=ByteArray(32){it.toByte()}
    val client=Proxy.newProxyInstance(KmsClient::class.java.classLoader,arrayOf(KmsClient::class.java)){_,method,args ->
        if(fail) throw IllegalStateException("Fake KMS unavailable")
        when(method.name){
            "generateDataKey"->{val request=args!![0] as GenerateDataKeyRequest
                contexts+=request.encryptionContext();val wrapped=UUID.randomUUID().toString();records[wrapped]=request.encryptionContext()
                GenerateDataKeyResponse.builder().plaintext(SdkBytes.fromByteArray(clear)).ciphertextBlob(SdkBytes.fromUtf8String(wrapped)).build()}
            "decrypt"->{val request=args!![0] as DecryptRequest
                check(records[request.ciphertextBlob().asUtf8String()]==request.encryptionContext())
                DecryptResponse.builder().plaintext(SdkBytes.fromByteArray(clear)).build()}
            "close"->null
            else->throw UnsupportedOperationException(method.name)
        }
    } as KmsClient
}
