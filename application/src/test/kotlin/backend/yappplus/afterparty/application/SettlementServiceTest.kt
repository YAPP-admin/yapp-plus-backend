package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy
import java.time.Clock

class SettlementServiceTest:FunSpec({
    test("빈사진생성도권한사전검사를통과하기전KMS나S3를호출하지않는다") {
        var cipherCalls=0;var storageCalls=0
        val port=Proxy.newProxyInstance(SettlementPort::class.java.classLoader,arrayOf(SettlementPort::class.java)){_,method,_->
            if(method.name=="participants")throw SettlementNotFoundException() else error("Mutation must not be reached")
        } as SettlementPort
        val photoPort=Proxy.newProxyInstance(SettlementPhotoPort::class.java.classLoader,arrayOf(SettlementPhotoPort::class.java)){_,_,_->error("Must not access photos")} as SettlementPhotoPort
        val storage=Proxy.newProxyInstance(SettlementImageStoragePort::class.java.classLoader,arrayOf(SettlementImageStoragePort::class.java)){_,_,_->storageCalls++;error("Must not call S3")} as SettlementImageStoragePort
        val cipher=object:SettlementAccountCipherPort{
            override fun encrypt(account:SettlementAccount,scope:SettlementAccountScope):ByteArray{cipherCalls++;error("Must not call KMS")}
            override fun decrypt(encrypted:ByteArray,scope:SettlementAccountScope):SettlementAccount=error("unused")
        }
        val service=SettlementService(port,cipher,SettlementPhotoService(photoPort,storage,Clock.systemUTC()))
        val input=SettlementInput(SettlementBank.HANA,SettlementAccount("001","예금주"),SettlementAmounts(1,200),setOf(2),emptyList())
        shouldThrow<SettlementNotFoundException>{service.create(1,3,input)}
        cipherCalls shouldBe 0;storageCalls shouldBe 0
    }
})
