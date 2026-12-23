package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringPostContent
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Clock

data class GatheringPostCreateTarget(val gatheringId: Long, val author: UserId)

interface GatheringPostCreatePort {
    fun reservePhoto(target: GatheringPostCreateTarget, reservation: GatheringPhotoReservation)

    fun uploadsToVerify(
        target: GatheringPostCreateTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation>

    /** Recheck authorization and consume verified reservations in the same transaction as the insert. */
    fun createPost(
        target: GatheringPostCreateTarget,
        week: GatheringWeek,
        content: GatheringPostContent,
        verifiedUploads: Set<GatheringPhotoReservation>,
    ): GatheringActivityPost
}

class GatheringPostCreation(
    private val posts: GatheringPostCreatePort,
    private val approval: MemberApprovalAccessService,
    private val uploads: GatheringPhotoUploadPort,
    private val reads: GatheringPhotoReadPort,
    private val clock: Clock,
) {
    fun reservePhoto(target: GatheringPostCreateTarget, spec: GatheringPhotoUploadSpec): GatheringPhotoUpload {
        approval.requireApproved(target.author)
        val reservation = newGatheringPhotoReservation(spec, clock.instant())
        val upload = uploads.signUpload(reservation, GATHERING_UPLOAD_TTL)
        posts.reservePhoto(target, reservation)
        return upload
    }

    fun createPost(
        target: GatheringPostCreateTarget,
        weekNumber: Int,
        body: String?,
        photoReferences: List<String>,
    ): GatheringActivityPostView {
        approval.requireApproved(target.author)
        val (week, content) = gatheringPostInput(weekNumber, body, photoReferences)
        val references = content.photoReferences
        if (references.toSet().size != references.size) throw InvalidGatheringPostWriteException()
        val verified = posts.uploadsToVerify(target, week, references)
        verified.forEach(uploads::verifyUpload)
        val photoUrls = references.map(reads::issueReadUrl)
        val post = posts.createPost(target, week, content, verified.toSet())
        return GatheringActivityPostView(post, false, photoUrls, references)
    }
}

class GatheringPostCreateForbiddenException : RuntimeException("Only current participants can create a post.")
class GatheringPostCreateClosedException : RuntimeException("The gathering is not active.")
