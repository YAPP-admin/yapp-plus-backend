package backend.yappplus.member.application

import backend.yappplus.user.GenerationAuthorizationRequest
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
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
    val memberships: List<MemberMembershipView>,
    val rejectionReason: String?,
)

data class MemberMembershipView(
    val generationId: Long,
    val joinedAs: MembershipEntryRole,
    val status: MembershipStatus,
    val position: Position?,
)

data class RosterCandidateView(
    val rosterEntryId: Long,
    val name: String,
    val phoneNumber: String,
    val generationId: Long,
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
    val generationId: Long?,
    val rosterEntryId: Long?,
)

data class RejectMemberCommand(
    val memberId: MemberId,
    val reason: String,
)

interface MemberApprovalPort {
    fun findPending(pageSize: Int, cursor: Long?): PendingMemberPage
    fun findDetail(memberId: MemberId): MemberDetailView?
    fun findRosterCandidates(memberId: MemberId, generationId: Long): List<RosterCandidateView>
    fun approve(command: ApproveMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView
    fun reject(command: RejectMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView
}

interface StaffAccessPort {
    fun authorize(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): StaffAuthorization
}

sealed interface StaffAuthorization {
    data class Authorized(val userId: Long) : StaffAuthorization
    data object Unauthorized : StaffAuthorization
    data object Forbidden : StaffAuthorization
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

    fun findRosterCandidates(memberId: Long, generationId: Long): List<RosterCandidateView> {
        require(generationId > 0) { "generationId must be positive." }
        findDetail(memberId)
        return port.findRosterCandidates(MemberId(memberId), generationId)
    }

    fun approve(command: ApproveMemberCommand, reviewerUserId: Long): MemberDetailView =
        port.approve(command, reviewerUserId, clock.instant())

    fun reject(command: RejectMemberCommand, reviewerUserId: Long): MemberDetailView =
        port.reject(command, reviewerUserId, clock.instant())
}

class MemberNotFoundException(memberId: Long) : RuntimeException("Member was not found: $memberId")
class MemberConflictException(message: String) : RuntimeException(message)
class InvalidMemberApprovalException(message: String) : RuntimeException(message)
