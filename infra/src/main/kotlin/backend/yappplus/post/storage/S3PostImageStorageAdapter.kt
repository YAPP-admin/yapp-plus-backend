package backend.yappplus.post.storage

import backend.yappplus.post.application.InspectedPostImage
import backend.yappplus.post.application.PostImageStorageException
import backend.yappplus.post.application.PostImageStoragePort
import backend.yappplus.post.application.PresignedPostImageDownload
import backend.yappplus.post.application.PresignedPostImageUpload
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.ChecksumMode
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Duration
import java.time.Instant

@Configuration(proxyBeanMethods = false)
internal class PostImageS3Configuration {
    @Bean
    fun postImageS3Client(@Value("\${yappplus.post.storage.region:ap-northeast-2}") region: String): S3Client =
        S3Client.builder()
            .region(Region.of(region))
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .build()

    @Bean
    fun postImageS3Presigner(@Value("\${yappplus.post.storage.region:ap-northeast-2}") region: String): S3Presigner =
        S3Presigner.builder().region(Region.of(region)).build()
}

@Component
internal class S3PostImageStorageAdapter(
    private val s3: S3Client,
    private val presigner: S3Presigner,
    @Value("\${yappplus.post.storage.bucket:}") private val bucket: String,
) : PostImageStoragePort {
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): PresignedPostImageUpload = storageCall {
        requireBucket()
        val request = PutObjectRequest.builder()
            .bucket(bucket)
            .key(imageKey)
            .contentType(contentType)
            .checksumSHA256(checksumSha256)
            .ifNoneMatch("*")
            .build()
        val presigned = presigner.presignPutObject(
            PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(request).build(),
        )
        PresignedPostImageUpload(
            imageKey = imageKey,
            uploadUrl = presigned.url().toExternalForm(),
            expiresAt = Instant.now().plus(ttl),
            requiredHeaders = mapOf(
                "Content-Type" to contentType,
                "x-amz-checksum-sha256" to checksumSha256,
                "If-None-Match" to "*",
            ),
        )
    }

    override fun inspect(imageKey: String): InspectedPostImage = storageCall {
        requireBucket()
        val response = s3.headObject(
            HeadObjectRequest.builder().bucket(bucket).key(imageKey).checksumMode(ChecksumMode.ENABLED).build(),
        )
        InspectedPostImage(
            contentType = response.contentType(),
            sizeBytes = response.contentLength(),
            checksumSha256 = response.checksumSHA256()
                ?: throw PostImageStorageException("이미지 체크섬을 확인할 수 없습니다."),
        )
    }

    override fun readPrefix(imageKey: String, maximumBytes: Int): ByteArray = storageCall {
        requireBucket()
        s3.getObjectAsBytes(
            GetObjectRequest.builder().bucket(bucket).key(imageKey).range("bytes=0-${maximumBytes - 1}").build(),
        ).asByteArray()
    }

    override fun presignGet(imageKey: String, ttl: Duration): PresignedPostImageDownload = storageCall {
        requireBucket()
        val issuedAt = Instant.now()
        val presigned = presigner.presignGetObject(
            GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(imageKey).build())
                .build(),
        )
        PresignedPostImageDownload(presigned.url().toExternalForm(), issuedAt.plus(ttl))
    }

    override fun delete(imageKey: String) {
        storageCall {
            requireBucket()
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(imageKey).build())
        }
    }

    override fun purgeVersions(imageKey: String, removeMarkers: Boolean) = storageCall {
        requireBucket()
        require(imageKey.startsWith("posts/")) { "Only post image keys may be purged." }
        // Hide versionless presigned GETs before deleting any older version.
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(imageKey).build())
        repeat(3) {
            val versions = listExactVersions(imageKey)
            versions.first.forEach { versionId ->
                s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(imageKey).versionId(versionId).build())
            }
            if (removeMarkers) {
                versions.second.forEach { versionId ->
                    s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(imageKey).versionId(versionId).build())
                }
            }
            val remaining = listExactVersions(imageKey)
            if (remaining.first.isEmpty() && (!removeMarkers || remaining.second.isEmpty())) return@storageCall
        }
        throw PostImageStorageException("공지 이미지 버전 삭제를 확인할 수 없습니다.")
    }

    private fun listExactVersions(imageKey: String): Pair<List<String>, List<String>> {
        val versions = mutableListOf<String>()
        val markers = mutableListOf<String>()
        var keyMarker: String? = null
        var versionIdMarker: String? = null
        do {
            val page = s3.listObjectVersions(
                ListObjectVersionsRequest.builder().bucket(bucket).prefix(imageKey)
                    .keyMarker(keyMarker).versionIdMarker(versionIdMarker).build(),
            )
            page.versions().filter { it.key() == imageKey }.forEach { versions += it.versionId() }
            page.deleteMarkers().filter { it.key() == imageKey }.forEach { markers += it.versionId() }
            keyMarker = page.nextKeyMarker()
            versionIdMarker = page.nextVersionIdMarker()
        } while (page.isTruncated == true)
        return versions to markers
    }

    private fun requireBucket() {
        if (bucket.isBlank()) throw PostImageStorageException("이미지 저장소가 설정되지 않았습니다.")
    }

    private fun <T> storageCall(block: () -> T): T = try {
        block()
    } catch (exception: PostImageStorageException) {
        throw exception
    } catch (exception: RuntimeException) {
        throw PostImageStorageException("이미지 저장에 실패했습니다.", exception)
    }
}
