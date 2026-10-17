package backend.yappplus.member.application

import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.Position
import backend.yappplus.user.GenerationAuthorizationRequest
import java.time.Clock
import java.time.Instant

data class PendingMemberView(
    val memberId: Long,
    val userId: Long,
    val name: String,
    val phoneNumber: String,
    val signedUpAt: Instant,
)

data class PendingMemberPage(
    val items: List<PendingMemberView>,
    val nextCursor: String?,
)

data class MemberDetailView(
    val memberId: Long,
    val userId: Long,
    val name: String,
    val phoneNumber: String,
    val signedUpAt: Instant,
    val reviewStatus: MemberReviewStatus,
    val role: MemberRole?,
    val position: Position?,
    val cohortIds: List<Long>,
    val rejectionReason: String?,
)

data class RosterCandidateView(
    val rosterEntryId: Long,
    val name: String,
    val phoneNumber: String,
    val cohortId: Long,
    val position: Position?,
)

enum class MemberApprovalType {
    ROSTER,
    MANUAL,
}

data class ApproveMemberCommand(
    val memberId: MemberId,
    val approvalType: MemberApprovalType,
    val role: MemberRole,
    val position: Position?,
    val phoneNumber: String?,
    val cohortId: Long?,
    val rosterEntryId: Long?,
)

data class RejectMemberCommand(
    val memberId: MemberId,
    val reason: String,
)

interface MemberApprovalPort {
    fun findPending(pageSize: Int, cursor: Long?): PendingMemberPage
    fun findDetail(memberId: MemberId): MemberDetailView?
    fun findRosterCandidates(memberId: MemberId, cohortId: Long): List<RosterCandidateView>
    fun approve(command: ApproveMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView
    fun reject(command: RejectMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView
}

interface AdminAccessPort {
    fun authorize(accessToken: String, now: Instant): AdminAuthorization

    /** Compatibility overload; new callers must provide the generation request context. */
    fun authorize(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): AdminAuthorization = authorize(accessToken, now)
}

sealed interface AdminAuthorization {
    data class Authorized(val userId: Long) : AdminAuthorization
    data object Unauthorized : AdminAuthorization
    data object Forbidden : AdminAuthorization
}

class MemberApprovalService(
    private val port: MemberApprovalPort,
    private val clock: Clock,
) {
    fun findPending(pageSize: Int, cursor: String?): PendingMemberPage {
        require(pageSize in 1..100) { "pageSize must be between 1 and 100." }
        val numericCursor = cursor?.toLongOrNull()?.takeIf { it > 0 }
        return port.findPending(pageSize, numericCursor)
    }

    fun findDetail(memberId: Long): MemberDetailView =
        port.findDetail(MemberId(memberId)) ?: throw MemberNotFoundException(memberId)

    fun findRosterCandidates(memberId: Long, cohortId: Long): List<RosterCandidateView> {
        require(cohortId > 0) { "cohortId must be positive." }
        findDetail(memberId)
        return port.findRosterCandidates(MemberId(memberId), cohortId)
    }

    fun approve(command: ApproveMemberCommand, reviewerUserId: Long): MemberDetailView =
        port.approve(command, reviewerUserId, clock.instant())

    fun reject(command: RejectMemberCommand, reviewerUserId: Long): MemberDetailView =
        port.reject(command, reviewerUserId, clock.instant())
}

class MemberNotFoundException(memberId: Long) : RuntimeException("Member was not found: $memberId")
class MemberConflictException(message: String) : RuntimeException(message)
class InvalidMemberApprovalException(message: String) : RuntimeException(message)
