package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringPostContent
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class GatheringPostEditTarget(val gatheringId: Long, val postId: Long, val author: UserId)

data class GatheringPhotoUploadSpec(val contentType: String, val sizeBytes: Long, val checksumSha256: String)

data class GatheringPhotoReservation(
    val reference: String,
    val spec: GatheringPhotoUploadSpec,
    val expiresAt: Instant,
)

data class GatheringPhotoUpload(
    val reference: String,
    val uploadUrl: String,
    val uploadHeaders: Map<String, String>,
    val uploadExpiresAt: Instant,
    val reservationExpiresAt: Instant,
)

interface GatheringPostEditPort {
    fun reservePhoto(target: GatheringPostEditTarget, reservation: GatheringPhotoReservation)

    fun uploadsToVerify(
        target: GatheringPostEditTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation>

    /** Recheck permissions and upload reservations, then replace post content and attach the uploads atomically. */
    fun edit(
        target: GatheringPostEditTarget,
        week: GatheringWeek,
        content: GatheringPostContent,
        verifiedUploads: Set<GatheringPhotoReservation>,
    )
}

interface GatheringPhotoUploadPort {
    fun signUpload(reservation: GatheringPhotoReservation, ttl: Duration): GatheringPhotoUpload
    fun verifyUpload(reservation: GatheringPhotoReservation)
}

class GatheringPostEdits(
    private val posts: GatheringPostEditPort,
    private val approval: MemberApprovalAccessService,
    private val photos: GatheringPhotoUploadPort,
    private val clock: Clock,
) {
    fun reservePhoto(target: GatheringPostEditTarget, spec: GatheringPhotoUploadSpec): GatheringPhotoUpload {
        approval.requireApproved(target.author)
        val reservation = newGatheringPhotoReservation(spec, clock.instant())
        posts.reservePhoto(target, reservation)
        return photos.signUpload(reservation, GATHERING_UPLOAD_TTL)
    }

    fun edit(target: GatheringPostEditTarget, weekNumber: Int, body: String?, photoReferences: List<String>) {
        approval.requireApproved(target.author)
        val (week, content) = gatheringPostInput(weekNumber, body, photoReferences)
        val uploads = posts.uploadsToVerify(target, week, content.photoReferences)
        uploads.forEach(photos::verifyUpload)
        posts.edit(target, week, content, uploads.toSet())
    }
}

internal val GATHERING_UPLOAD_TTL: Duration = Duration.ofMinutes(5)

internal fun newGatheringPhotoReservation(
    spec: GatheringPhotoUploadSpec,
    now: Instant,
    prefix: String = "gathering-post-uploads",
): GatheringPhotoReservation {
    val decodedChecksum = try {
        Base64.getDecoder().decode(spec.checksumSha256)
    } catch (_: IllegalArgumentException) {
        throw InvalidGatheringPostWriteException()
    }
    if (spec.contentType !in setOf("image/jpeg", "image/png") || spec.sizeBytes !in 1..10_485_760 ||
        decodedChecksum.size != 32 || Base64.getEncoder().encodeToString(decodedChecksum) != spec.checksumSha256
    ) {
        throw InvalidGatheringPostWriteException()
    }
    return GatheringPhotoReservation(
        "$prefix/${UUID.randomUUID()}", spec, now.plus(Duration.ofHours(1)),
    )
}

internal fun gatheringPostInput(
    weekNumber: Int,
    body: String?,
    photoReferences: List<String>,
): Pair<GatheringWeek, GatheringPostContent> {
    return try {
        require(body?.contains('\u0000') != true && photoReferences.none { '\u0000' in it })
        GatheringWeek(weekNumber) to GatheringPostContent(body, photoReferences)
    } catch (_: IllegalArgumentException) {
        throw InvalidGatheringPostWriteException()
    }
}

class InvalidGatheringPostWriteException : RuntimeException("Invalid gathering post or photo upload request.")
class InvalidGatheringPhotoUploadException : RuntimeException("Photo is not on this post or is not a valid completed upload.")
class GatheringPostEditForbiddenException : RuntimeException("Only the author who currently participates can edit this post.")
class GatheringPostEditClosedException : RuntimeException("The gathering is not active.")
class GatheringPostFutureWeekException : RuntimeException("A future activity week cannot be selected.")
