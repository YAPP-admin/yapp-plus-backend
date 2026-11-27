package backend.yappplus.afterparty.storage

import backend.yappplus.afterparty.application.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.*
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.lang.reflect.Proxy
import java.time.Duration

class S3SettlementImageAdapterTest:FunSpec({
    val signer=S3Presigner.builder().region(Region.AP_NORTHEAST_2).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("fake-access","fake-secret"))).build()
    afterSpec{signer.close()}
    test("실제SDK서명은체크섬·타입·중복방지헤더와버전고정5분이하GET을포함한다"){
        val fake=FakeSettlementS3();val adapter=S3SettlementImageAdapter(fake.client,signer,"example-test-images")
        val signed=adapter.presignPut("afterparty/settlements/a","image/png","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",Duration.ofSeconds(99))
        signed.first shouldContain "X-Amz-Expires=99"
        signed.second.keys shouldBe setOf("Content-Type","x-amz-checksum-sha256","If-None-Match")
        val get=adapter.presignGet("afterparty/settlements/a","v1",Duration.ofSeconds(1))
        get shouldContain "versionId=v1"
        get shouldContain "X-Amz-Expires=1"
    }
    test("실제HEAD요청은체크섬모드와등록메타데이터를복원하고8바이트range를버전으로조회한다"){
        val fake=FakeSettlementS3();val adapter=S3SettlementImageAdapter(fake.client,signer,"example-test-images")
        val result=adapter.inspect("afterparty/settlements/a")
        fake.head!!.checksumMode() shouldBe ChecksumMode.ENABLED
        result shouldBe SettlementImageMetadata("image/png",8,"checksum","v1")
        adapter.prefix("afterparty/settlements/a","v1").size shouldBe 8
        fake.get!!.range() shouldBe "bytes=0-7"
        fake.get!!.versionId() shouldBe "v1"
    }
    test("모든페이지의정확히같은key버전과삭제마커만삭제한다"){
        val fake=FakeSettlementS3();val adapter=S3SettlementImageAdapter(fake.client,signer,"example-test-images")
        adapter.deleteVersions("afterparty/settlements/a")
        fake.deleted.map{it.versionId()} shouldBe listOf("v1","v2","marker")
        fake.deleted.all{it.key()=="afterparty/settlements/a"} shouldBe true
        fake.listCalls shouldBe 2
    }
    test("S3없음과외부실패를전용port오류로변환하고원문SDK예외를노출하지않는다"){
        val fake=FakeSettlementS3();val adapter=S3SettlementImageAdapter(fake.client,signer,"example-test-images")
        fake.failure=404;shouldThrow<SettlementNotFoundException>{adapter.inspect("key")}
        fake.failure=503;shouldThrow<SettlementUnavailableException>{adapter.inspect("key")}
        shouldThrow<SettlementUnavailableException>{S3SettlementImageAdapter(fake.client,signer,"").presignGet("key","v",Duration.ofSeconds(5))}
    }
})
private class FakeSettlementS3{
    var head:HeadObjectRequest?=null;var get:GetObjectRequest?=null;var failure:Int?=null;var listCalls=0
    val deleted=mutableListOf<DeleteObjectRequest>()
    val client=Proxy.newProxyInstance(S3Client::class.java.classLoader,arrayOf(S3Client::class.java)){_,method,args->
        failure?.let{throw S3Exception.builder().statusCode(it).message("private vendor detail").build()}
        when(method.name){
            "headObject"->{head=args!![0]as HeadObjectRequest;HeadObjectResponse.builder().contentType("image/png").contentLength(8).checksumSHA256("checksum").versionId("v1").build()}
            "getObjectAsBytes"->{get=args!![0]as GetObjectRequest;ResponseBytes.fromByteArray(GetObjectResponse.builder().build(),ByteArray(8))}
            "listObjectVersions"->{val request=args!![0]as ListObjectVersionsRequest;listCalls++
                if(request.keyMarker()==null)ListObjectVersionsResponse.builder().versions(ObjectVersion.builder().key(request.prefix()).versionId("v1").build(),ObjectVersion.builder().key("different-key").versionId("other").build()).isTruncated(true).nextKeyMarker(request.prefix()).nextVersionIdMarker("v1").build()
                else ListObjectVersionsResponse.builder().versions(ObjectVersion.builder().key(request.prefix()).versionId("v2").build()).deleteMarkers(DeleteMarkerEntry.builder().key(request.prefix()).versionId("marker").build()).isTruncated(false).build()}
            "deleteObject"->{deleted+=args!![0]as DeleteObjectRequest;DeleteObjectResponse.builder().build()}
            else->throw UnsupportedOperationException(method.name)
        }
    }as S3Client
}
