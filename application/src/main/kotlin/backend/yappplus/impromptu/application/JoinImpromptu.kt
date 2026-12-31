package backend.yappplus.impromptu.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

class ImpromptuAlreadyParticipatingException : RuntimeException("이미 참여한 번개예요")
class ImpromptuRecruitmentClosedException : RuntimeException("모집이 마감됐어요")

interface JoinImpromptuPort {
    /** Rechecks eligibility and serializes participation with recruitment and visibility changes. */
    fun join(userId: UserId, impromptuId: Long)
}

class JoinImpromptu(
    private val persistence: JoinImpromptuPort,
    private val approval: MemberApprovalAccessService,
) {
    fun join(userId: UserId, impromptuId: Long) {
        approval.requireApproved(userId)
        persistence.join(userId, impromptuId)
    }
}
