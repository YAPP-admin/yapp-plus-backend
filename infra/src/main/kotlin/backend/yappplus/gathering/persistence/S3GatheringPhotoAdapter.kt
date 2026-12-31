package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.application.GATHERING_PHOTO_READ_TTL
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import jakarta.annotation.PreDestroy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.ChecksumMode
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Duration

@Component
internal class S3GatheringPhotoAdapter(
    @Value("\${GATHERING_PHOTO_BUCKET:\${POST_IMAGE_BUCKET:}}") private val bucket: String,
    @Value("\${GATHERING_PHOTO_REGION:\${AWS_REGION:ap-northeast-2}}") region: String,
) : GatheringPhotoReadPort, GatheringPhotoUploadPort {
    private val presigner = S3Presigner.builder().region(Region.of(region)).build()
    private val s3 = S3Client.builder().region(Region.of(region)).build()

    override fun issueReadUrl(reference: String): String = storageCall {
        val request = GetObjectPresignRequest.builder()
            .signatureDuration(GATHERING_PHOTO_READ_TTL)
            .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(reference).build())
            .build()
        presigner.presignGetObject(request).url().toExternalForm()
    }

    override fun signUpload(reservation: GatheringPhotoReservation, ttl: Duration): GatheringPhotoUpload = storageCall {
        val spec = reservation.spec
        val request = PutObjectRequest.builder().bucket(bucket).key(reservation.reference)
            .contentType(spec.contentType).contentLength(spec.sizeBytes).checksumSHA256(spec.checksumSha256)
            .ifNoneMatch("*").build()
        val signed = presigner.presignPutObject(
            PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(request).build(),
        )
        val headers = signed.signedHeaders().filterKeys { !it.equals("host", ignoreCase = true) }
            .mapValues { (_, values) -> values.joinToString(",") }
        GatheringPhotoUpload(
            reservation.reference, signed.url().toExternalForm(), headers, signed.expiration(), reservation.expiresAt,
        )
    }

    override fun verifyUpload(reservation: GatheringPhotoReservation) {
        storageCall {
            val reference = reservation.reference
            val spec = reservation.spec
            val head = try {
                s3.headObject(
                    HeadObjectRequest.builder().bucket(bucket).key(reference).checksumMode(ChecksumMode.ENABLED).build(),
                )
            } catch (failure: S3Exception) {
                // S3 returns 403 for a missing object when the role has no bucket-list permission.
                if (failure.statusCode() == 403 || failure.statusCode() == 404) throw InvalidGatheringPhotoUploadException()
                throw failure
            }
            if (head.contentType() != spec.contentType || head.contentLength() != spec.sizeBytes ||
                head.checksumSHA256() != spec.checksumSha256
            ) {
                throw InvalidGatheringPhotoUploadException()
            }
            val signature = if (spec.contentType == "image/jpeg") JPEG_SIGNATURE else PNG_SIGNATURE
            if (spec.sizeBytes < signature.size) throw InvalidGatheringPhotoUploadException()
            val prefix = s3.getObjectAsBytes(
                GetObjectRequest.builder().bucket(bucket).key(reference)
                    .range("bytes=0-${signature.lastIndex}").build(),
            ).asByteArray()
            if (!prefix.contentEquals(signature)) throw InvalidGatheringPhotoUploadException()
        }
    }

    private inline fun <T> storageCall(block: () -> T): T {
        if (bucket.isBlank()) throw GatheringPhotoUnavailableException()
        return try {
            block()
        } catch (failure: SdkException) {
            throw GatheringPhotoUnavailableException(failure)
        }
    }

    @PreDestroy
    fun close() {
        s3.close()
        presigner.close()
    }

    private companion object {
        val JPEG_SIGNATURE = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    }
}
