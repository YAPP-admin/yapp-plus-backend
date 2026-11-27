package backend.yappplus.afterparty.application

import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import java.util.Base64

class SettlementPhotoServiceTest:FunSpec({
    val now=Instant.parse("2035-01-01T00:00:00Z")
    test("조회URL은보관기한의정수초를내림하여1초미만이면발급하지않는다"){
        val storage=PhotoStorageFake()
        val service=SettlementPhotoService(PhotoPortFake(now),storage,Clock.fixed(now,ZoneOffset.UTC))
        val base=SettlementPhoto(1,"key","version",now,now.plusNanos(999_999_999))
        service.read(base).readUrl shouldBe null
        storage.readTtls shouldBe emptyList()
        val one=service.read(base.copy(expiresAt=now.plusSeconds(1)))
        one.readUrl shouldBe "read"
        one.expiresAt shouldBe now.plusSeconds(1)
        storage.readTtls shouldBe listOf(Duration.ofSeconds(1))
        service.read(base.copy(expiresAt=now.plusSeconds(301))).expiresAt shouldBe now.plusSeconds(300)
        service.read(base.copy(expiresAt=now.plusSeconds(300),removed=true)).readUrl shouldBe null
    }
    test("사진0개는허용하고6개·중복·잘못된형식과10MB초과를외부호출전에거절한다"){
        val storage=PhotoStorageFake();val service=SettlementPhotoService(PhotoPortFake(now),storage,Clock.fixed(now,ZoneOffset.UTC))
        service.inspect(1,1,null,emptyList()) shouldBe emptyList()
        shouldThrow<IllegalArgumentException>{service.inspect(1,1,null,(1L..6L).toList())}
        shouldThrow<IllegalArgumentException>{service.inspect(1,1,null,listOf(1,1))}
        val checksum=Base64.getEncoder().encodeToString(ByteArray(32))
        shouldThrow<IllegalArgumentException>{service.presign(1,1,null,"photo.bmp","image/bmp",10,checksum)}
        shouldThrow<IllegalArgumentException>{service.presign(1,1,null,"photo.png","image/png",10_485_761,checksum)}
        service.presign(1,1,null,"photo.png","image/png",10_485_760,checksum).imageId shouldBe 1L
    }
    test("예약메타데이터와실제체크섬·크기·매직바이트를확인한다"){
        val port=PhotoPortFake(now);val storage=PhotoStorageFake();val service=SettlementPhotoService(port,storage,Clock.fixed(now,ZoneOffset.UTC))
        service.inspect(1,1,null,listOf(1)) shouldBe listOf(SettlementInspectedPhoto(1,"v1"))
        storage.metadata=storage.metadata.copy(checksum="different")
        shouldThrow<IllegalArgumentException>{service.inspect(1,1,null,listOf(1))}
        storage.metadata=storage.metadata.copy(checksum="sha");storage.magic=byteArrayOf(1,2,3)
        shouldThrow<IllegalArgumentException>{service.inspect(1,1,null,listOf(1))}
        port.expired=true
        shouldThrow<IllegalArgumentException>{service.inspect(1,1,null,listOf(1))}
    }
    test("예약잠금대기후남은기간만서명하고예약이끝났으면PUTURL을발급하지않는다"){
        var at=now
        val clock=object:Clock(){override fun instant()=at;override fun getZone()=ZoneOffset.UTC;override fun withZone(zone:java.time.ZoneId):Clock=this}
        val port=PhotoPortFake(now);val storage=PhotoStorageFake();val service=SettlementPhotoService(port,storage,clock)
        port.onReserve={at=now.plusSeconds(300)}
        val checksum=Base64.getEncoder().encodeToString(ByteArray(32))
        shouldThrow<IllegalArgumentException>{service.presign(1,1,null,"p.png","image/png",8,checksum)}
        storage.putCalls shouldBe 0
        at=now;port.onReserve={at=now.plusMillis(200500)}
        service.presign(1,1,null,"p.png","image/png",8,checksum).expiresAt shouldBe now.plusMillis(299500)
        storage.putTtl shouldBe Duration.ofSeconds(99)
    }
    test("정리외부실패는작업을완료로기록하지않고재시도대상으로넘긴다"){
        val port=PhotoPortFake(now);val storage=PhotoStorageFake();storage.deleteFailure=true
        val service=SettlementPhotoService(port,storage,Clock.fixed(now,ZoneOffset.UTC))
        service.cleanup() shouldBe 1
        port.finishedSuccess shouldBe false
    }
})
private class PhotoPortFake(val now:Instant):SettlementPhotoPort{
    var expired=false;var finishedSuccess:Boolean?=null;var onReserve:()->Unit={}
    override fun reserve(afterpartyId:Long,userId:Long,settlementId:Long?,key:String,contentType:String,bytes:Long,checksum:String,until:Instant):Long{onReserve();return 1L}
    override fun reservations(afterpartyId:Long,userId:Long,settlementId:Long?,ids:List<Long>)=listOf(SettlementPhotoReservation(1,"key",userId,afterpartyId,"image/png",8,"sha",if(expired)now else now.plusSeconds(300),null,null,null,false))
    override fun claimCleanup(now:Instant,limit:Int)=listOf(SettlementPhotoDeletion(1,"key",UUID.randomUUID(),now))
    override fun finishCleanup(candidate:SettlementPhotoDeletion,now:Instant,success:Boolean){finishedSuccess=success}
}
private class PhotoStorageFake:SettlementImageStoragePort{
    var metadata=SettlementImageMetadata("image/png",8,"sha","v1")
    var magic=listOf(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a).map(Int::toByte).toByteArray()
    var deleteFailure=false;var putCalls=0;var putTtl:Duration?=null;val readTtls=mutableListOf<Duration>()
    override fun presignPut(key:String,contentType:String,checksum:String,ttl:Duration):Pair<String,Map<String,String>>{putCalls++;putTtl=ttl;return "upload" to emptyMap()}
    override fun inspect(key:String)=metadata
    override fun prefix(key:String,versionId:String)=magic
    override fun presignGet(key:String,versionId:String,ttl:Duration):String{readTtls+=ttl;return "read"}
    override fun deleteVersions(key:String){if(deleteFailure)throw SettlementUnavailableException()}
}
