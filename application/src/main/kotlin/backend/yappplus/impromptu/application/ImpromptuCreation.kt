package backend.yappplus.impromptu.application

import backend.yappplus.gathering.application.GATHERING_UPLOAD_TTL
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import backend.yappplus.gathering.application.InvalidGatheringPostWriteException
import backend.yappplus.gathering.application.newGatheringPhotoReservation
import backend.yappplus.impromptu.ImpromptuDraft
import backend.yappplus.impromptu.ImpromptuRecordDraft
import backend.yappplus.impromptu.ImpromptuRecruitment
import backend.yappplus.impromptu.InvalidImpromptuException
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Clock
import java.time.Instant

class InvalidImpromptuPhotoException : RuntimeException("Invalid or unavailable impromptu photo reservation.")
class ImpromptuUnavailableException(cause: Throwable) : RuntimeException("Impromptu service is unavailable.", cause)
class ImpromptuHostRequiredException : RuntimeException("Only the impromptu host can perform this action.")
class ImpromptuEditConflictException : RuntimeException("The current impromptu state does not allow these changes.")

class ImpromptuHostCannotCancelException : RuntimeException("The host cannot cancel participation.")
class ImpromptuCancellationConflictException(message: String) : RuntimeException(message)

class ImpromptuParticipantRequiredException : RuntimeException("Only active impromptu participants can write records.")
class ImpromptuReopenConflictException : RuntimeException("The current impromptu state does not allow reopening recruitment.")

interface ImpromptuCreationPort {
    fun closeRecruitment(host: UserId, id: Long)
    fun reserve(host: UserId, reservation: GatheringPhotoReservation, recordImpromptuId: Long? = null)
    fun findReservation(host: UserId, reference: String, now: Instant, recordImpromptuId: Long? = null): GatheringPhotoReservation?

    /** Rechecks host eligibility and consumes the verified reservation atomically with creation and host participation. */
    fun create(host: UserId, draft: ImpromptuDraft, verified: GatheringPhotoReservation): Long
    fun edit(host: UserId, id: Long, draft: ImpromptuDraft, verify: (String, Instant) -> GatheringPhotoReservation)

    fun cancelParticipation(userId: UserId, id: Long)

    /** Rechecks eligibility and ownership under the write lock and preserves the first deletion timestamp. */
    fun delete(host: UserId, id: Long)
    fun requireRecordAccess(author: UserId, id: Long)
    fun createRecord(author: UserId, id: Long, draft: ImpromptuRecordDraft, verified: List<GatheringPhotoReservation>): Long
    fun reopenRecruitment(host: UserId, id: Long, recruitment: ImpromptuRecruitment)
}

class ImpromptuCreation(
    private val persistence: ImpromptuCreationPort,
    private val approval: MemberApprovalAccessService,
    private val photos: GatheringPhotoUploadPort,
    private val clock: Clock,
) {
    fun reserve(host: UserId, spec: GatheringPhotoUploadSpec) = reservePhoto(host, spec, null)

    fun reserveRecordPhoto(author: UserId, id: Long, spec: GatheringPhotoUploadSpec) =
        reservePhoto(author, spec, id)

    fun createRecord(author: UserId, id: Long, draft: ImpromptuRecordDraft): Long {
        approval.requireApproved(author)
        persistence.requireRecordAccess(author, id)
        val now = clock.instant()
        val verified = draft.photoReferences.map { verify(author, it, now, id) }
        return persistence.createRecord(author, id, draft, verified)
    }

    private fun reservePhoto(host: UserId, spec: GatheringPhotoUploadSpec, recordImpromptuId: Long?): GatheringPhotoUpload {
        approval.requireApproved(host)
        recordImpromptuId?.let { persistence.requireRecordAccess(host, it) }
        val prefix = if (recordImpromptuId == null) "impromptu/thumbnails" else "impromptu/records"
        val reservation = try {
            newGatheringPhotoReservation(spec, clock.instant(), prefix)
        } catch (_: InvalidGatheringPostWriteException) {
            throw InvalidImpromptuPhotoException()
        }
        val upload = try {
            photos.signUpload(reservation, GATHERING_UPLOAD_TTL)
        } catch (failure: GatheringPhotoUnavailableException) {
            throw ImpromptuUnavailableException(failure)
        }
        persistence.reserve(host, reservation, recordImpromptuId)
        return upload
    }

    fun create(host: UserId, draft: ImpromptuDraft): Long {
        approval.requireApproved(host)
        val now = clock.instant()
        draft.requireOpenAt(now)
        val reference = draft.thumbnailReference ?: throw InvalidImpromptuException()
        return persistence.create(host, draft, verify(host, reference, now))
    }

    fun edit(host: UserId, id: Long, draft: ImpromptuDraft) {
        approval.requireApproved(host)
        persistence.edit(host, id, draft) { reference, now -> verify(host, reference, now) }
    }

    fun closeRecruitment(host: UserId, id: Long) {
        approval.requireApproved(host)
        persistence.closeRecruitment(host, id)
    }

    fun delete(host: UserId, id: Long) {
        approval.requireApproved(host)
        persistence.delete(host, id)
    }

    fun cancelParticipation(userId: UserId, id: Long) {
        approval.requireApproved(userId)
        persistence.cancelParticipation(userId, id)
    }

    fun reopenRecruitment(host: UserId, id: Long, recruitment: ImpromptuRecruitment) {
        approval.requireApproved(host)
        persistence.reopenRecruitment(host, id, recruitment)
    }

    private fun verify(
        host: UserId, reference: String, now: Instant, recordImpromptuId: Long? = null,
    ): GatheringPhotoReservation {
        val reservation = persistence.findReservation(host, reference, now, recordImpromptuId)
            ?: throw InvalidImpromptuPhotoException()
        try {
            photos.verifyUpload(reservation)
        } catch (_: InvalidGatheringPhotoUploadException) {
            throw InvalidImpromptuPhotoException()
        } catch (failure: GatheringPhotoUnavailableException) {
            throw ImpromptuUnavailableException(failure)
        }
        return reservation
    }
}
