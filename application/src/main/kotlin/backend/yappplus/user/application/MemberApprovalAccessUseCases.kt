package backend.yappplus.user.application

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId

fun interface MemberApprovalQueryPort {
    /** Current status of a non-deleted user; missing Member is not approval. */
    fun findReviewStatus(userId: UserId): MemberReviewStatus?
}

class MemberApprovalRequiredException : RuntimeException("Member approval is required.")
class MemberApprovalCheckUnavailableException(cause: Throwable? = null) : RuntimeException("Member approval could not be checked.", cause)

class MemberApprovalAccessService(private val port: MemberApprovalQueryPort) {
    fun requireApprovedOrPendingForDevice(userId: UserId) {
        if (port.findReviewStatus(userId) !in setOf(MemberReviewStatus.APPROVED, MemberReviewStatus.PENDING)) throw MemberApprovalRequiredException()
    }

    fun requireApproved(userId: UserId) {
        if (port.findReviewStatus(userId) != MemberReviewStatus.APPROVED) throw MemberApprovalRequiredException()
    }
}
