package backend.yappplus.user

import backend.yappplus.staff.StaffId
import java.time.Instant

@JvmInline
value class MemberId(val value: Long) {
    init {
        require(value > 0) { "Member id must be positive." }
    }
}

enum class MemberReviewStatus {
    PENDING,
    APPROVED,
    REJECTED,
}

enum class MemberRole {
    PLAYER,
    OB,
}

class Member(
    val id: MemberId? = null,
    val userId: UserId,
    reviewStatus: MemberReviewStatus = MemberReviewStatus.PENDING,
    role: MemberRole? = null,
    reviewedByStaffId: StaffId? = null,
    reviewedAt: Instant? = null,
    rejectionReason: String? = null,
) {
    var reviewStatus: MemberReviewStatus = reviewStatus
        private set

    var role: MemberRole? = role
        private set

    var reviewedByStaffId: StaffId? = reviewedByStaffId
        private set

    var reviewedAt: Instant? = reviewedAt
        private set

    var rejectionReason: String? = rejectionReason
        private set

    init {
        validateState()
    }

    fun approve(
        role: MemberRole,
        reviewedByStaffId: StaffId,
        reviewedAt: Instant,
    ) {
        require(reviewStatus == MemberReviewStatus.PENDING) { "Only a pending member can be approved." }
        this.reviewStatus = MemberReviewStatus.APPROVED
        this.role = role
        this.reviewedByStaffId = reviewedByStaffId
        this.reviewedAt = reviewedAt
        this.rejectionReason = null
        validateState()
    }

    fun reject(
        reason: String,
        reviewedByStaffId: StaffId,
        reviewedAt: Instant,
    ) {
        require(reason.isNotBlank()) { "Member rejection reason must not be blank." }
        require(reason.length <= MAX_REJECTION_REASON_LENGTH) {
            "Member rejection reason must be $MAX_REJECTION_REASON_LENGTH characters or fewer."
        }
        require(reviewStatus == MemberReviewStatus.PENDING) { "Only a pending member can be rejected." }
        this.reviewStatus = MemberReviewStatus.REJECTED
        this.reviewedByStaffId = reviewedByStaffId
        this.reviewedAt = reviewedAt
        this.rejectionReason = reason
        validateState()
    }

    private fun validateState() {
        when (reviewStatus) {
            MemberReviewStatus.PENDING -> require(
                role == null && reviewedByStaffId == null && reviewedAt == null && rejectionReason == null,
            ) { "A pending member must not have review details." }

            MemberReviewStatus.APPROVED -> require(
                role != null && reviewedByStaffId != null && reviewedAt != null && rejectionReason == null,
            ) { "An approved member must have approval details." }

            MemberReviewStatus.REJECTED -> require(
                reviewedByStaffId != null && reviewedAt != null && !rejectionReason.isNullOrBlank(),
            ) { "A rejected member must have rejection details." }
        }
    }

    private companion object {
        const val MAX_REJECTION_REASON_LENGTH = 2_000
    }
}
