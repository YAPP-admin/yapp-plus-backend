package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import jakarta.annotation.PreDestroy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.time.Duration

@Component
internal class S3GatheringPhotoReadAdapter(
    @Value("\${GATHERING_PHOTO_BUCKET:}") private val bucket: String,
    @Value("\${GATHERING_PHOTO_REGION:ap-northeast-2}") region: String,
) : GatheringPhotoReadPort {
    private val presigner = S3Presigner.builder().region(Region.of(region)).build()

    override fun issueReadUrl(reference: String): String {
        if (bucket.isBlank()) throw GatheringPhotoUnavailableException()
        val request = GetObjectPresignRequest.builder()
            .signatureDuration(Duration.ofMinutes(5))
            .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(reference).build())
            .build()
        return try {
            presigner.presignGetObject(request).url().toExternalForm()
        } catch (failure: SdkException) {
            throw GatheringPhotoUnavailableException(failure)
        }
    }

    @PreDestroy
    fun close() = presigner.close()
}
