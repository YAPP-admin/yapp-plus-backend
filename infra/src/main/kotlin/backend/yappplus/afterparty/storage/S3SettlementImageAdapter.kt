package backend.yappplus.afterparty.storage

import backend.yappplus.afterparty.application.*
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.*
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.time.Duration

@Component
class S3SettlementImageAdapter(private val s3: S3Client, private val signer: S3Presigner,
    @Value("\${yappplus.post.storage.bucket:}") private val bucket: String) : SettlementImageStoragePort {
    override fun presignPut(key: String, contentType: String, checksum: String, ttl: Duration): Pair<String,Map<String,String>> = call {
        val request = PutObjectRequest.builder().bucket(bucket()).key(key).contentType(contentType).checksumSHA256(checksum).ifNoneMatch("*").build()
        signer.presignPutObject { it.signatureDuration(ttl).putObjectRequest(request) }.url().toString() to
            mapOf("Content-Type" to contentType,"x-amz-checksum-sha256" to checksum,"If-None-Match" to "*")
    }
    override fun inspect(key: String): SettlementImageMetadata = call {
        val found = s3.headObject(HeadObjectRequest.builder().bucket(bucket()).key(key).checksumMode(ChecksumMode.ENABLED).build())
        SettlementImageMetadata(found.contentType(),found.contentLength(),requireNotNull(found.checksumSHA256()),requireNotNull(found.versionId()))
    }
    override fun prefix(key: String, versionId: String): ByteArray = call {
        s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket()).key(key).versionId(versionId).range("bytes=0-7").build()).asByteArray()
    }
    override fun presignGet(key: String, versionId: String, ttl: Duration): String = call {
        signer.presignGetObject { it.signatureDuration(ttl).getObjectRequest { r -> r.bucket(bucket()).key(key).versionId(versionId) } }.url().toString()
    }
    override fun deleteVersions(key: String) { call {
        var keyMarker:String?=null
        var versionMarker:String?=null
        do {
            val page=s3.listObjectVersions(ListObjectVersionsRequest.builder().bucket(bucket()).prefix(key).keyMarker(keyMarker).versionIdMarker(versionMarker).build())
            page.versions().filter { it.key() == key }.forEach { version -> s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket()).key(key).versionId(version.versionId()).build()) }
            page.deleteMarkers().filter { it.key() == key }.forEach { marker -> s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket()).key(key).versionId(marker.versionId()).build()) }
            val truncated=page.isTruncated==true
            if(!truncated)break
            check(page.nextKeyMarker()!=keyMarker || page.nextVersionIdMarker()!=versionMarker)
            keyMarker=page.nextKeyMarker();versionMarker=page.nextVersionIdMarker()
        } while(true)
    } }
    private fun bucket(): String = bucket.also { check(it.isNotBlank()) }
    private fun <T> call(block: () -> T): T = try { block() }
    catch (e: S3Exception) { if (e.statusCode() == 404) throw SettlementNotFoundException() else throw SettlementUnavailableException(e) }
    catch (e: RuntimeException) { throw SettlementUnavailableException(e) }
}
