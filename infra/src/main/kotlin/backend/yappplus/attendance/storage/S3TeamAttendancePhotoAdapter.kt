package backend.yappplus.attendance.storage

import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoInvalidException
import backend.yappplus.attendance.application.TeamPhotoStorageException
import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.attendance.application.TeamPhotoUploadUrl
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.ChecksumMode
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Duration
import java.time.Instant

@Component
internal class S3TeamAttendancePhotoAdapter(
    private val s3: S3Client,
    private val presigner: S3Presigner,
    @Value("\${yappplus.post.storage.bucket:}") private val bucket: String,
) : TeamPhotoStoragePort {
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl = storageCall {
        val request = PutObjectRequest.builder().bucket(bucket()).key(imageKey).contentType(contentType)
            .checksumSHA256(checksumSha256).ifNoneMatch("*").build()
        val signed = presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(request).build())
        TeamPhotoUploadUrl(imageKey, signed.url().toExternalForm(), mapOf(
            "Content-Type" to contentType, "x-amz-checksum-sha256" to checksumSha256, "If-None-Match" to "*",
        ), Instant.now().plus(ttl))
    }

    override fun inspect(imageKey: String): TeamPhotoInspect = storageCall {
        val result = s3.headObject(HeadObjectRequest.builder().bucket(bucket()).key(imageKey).checksumMode(ChecksumMode.ENABLED).build())
        TeamPhotoInspect(result.contentType(), result.contentLength(),
            result.checksumSHA256() ?: throw TeamPhotoInvalidException("Image checksum is missing."),
            result.versionId() ?: throw TeamPhotoStorageException(),
            result.lastModified() ?: throw TeamPhotoStorageException())
    }

    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = storageCall {
        s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket()).key(imageKey).versionId(versionId)
            .range("bytes=0-${maximumBytes - 1}").build()).asByteArray()
    }

    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String = storageCall {
        presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl)
            .getObjectRequest(GetObjectRequest.builder().bucket(bucket()).key(imageKey).versionId(versionId).build())
            .build()).url().toExternalForm()
    }

    override fun deleteAllVersions(imageKey: String) {
        storageCall {
            val request = ListObjectVersionsRequest.builder().bucket(bucket()).prefix(imageKey).build()
            s3.listObjectVersionsPaginator(request).forEach { page ->
                page.versions().filter { it.key() == imageKey }.forEach { version ->
                    s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket()).key(imageKey).versionId(version.versionId()).build())
                }
                page.deleteMarkers().filter { it.key() == imageKey }.forEach { marker ->
                    s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket()).key(imageKey).versionId(marker.versionId()).build())
                }
            }
        }
    }

    private fun bucket(): String = bucket.takeIf(String::isNotBlank) ?: throw TeamPhotoStorageException()
    private fun <T> storageCall(block: () -> T): T = try { block() }
    catch (failure: TeamPhotoInvalidException) { throw failure }
    catch (failure: TeamPhotoStorageException) { throw failure }
    catch (failure: S3Exception) {
        if (failure.statusCode() == 404) throw TeamPhotoInvalidException("Uploaded image was not found.")
        throw TeamPhotoStorageException(failure)
    }
    catch (failure: RuntimeException) { throw TeamPhotoStorageException(failure) }
}
