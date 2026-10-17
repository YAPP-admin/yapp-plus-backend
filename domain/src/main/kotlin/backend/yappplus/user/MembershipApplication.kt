package backend.yappplus.user

import java.time.Instant

@JvmInline
value class MembershipApplicationId(val value: Long) {
    init {
        require(value > 0) { "Membership application id must be positive." }
    }
}

enum class MembershipApplicationStatus {
    PENDING,
    APPROVED,
    REJECTED,
}

class MembershipApplication(
    val id: MembershipApplicationId? = null,
    val userId: UserId,
    val generationId: GenerationId,
    val rosterEntryId: GenerationRosterEntryId?,
    val appliedName: String,
    val appliedPhoneNumber: PhoneNumber,
    val submittedAt: Instant,
    status: MembershipApplicationStatus = MembershipApplicationStatus.PENDING,
    reviewedByUserId: UserId? = null,
    reviewedAt: Instant? = null,
    rejectionReason: String? = null,
    approvedMembershipId: MembershipId? = null,
) {
    var status: MembershipApplicationStatus = status
        private set

    var reviewedByUserId: UserId? = reviewedByUserId
        private set

    var reviewedAt: Instant? = reviewedAt
        private set

    var rejectionReason: String? = rejectionReason
        private set

    var approvedMembershipId: MembershipId? = approvedMembershipId
        private set

    init {
        require(appliedName.isNotBlank()) { "Membership application name must not be blank." }
        require(appliedName.length <= MAX_NAME_LENGTH) {
            "Membership application name must be $MAX_NAME_LENGTH characters or fewer."
        }
        validateState()
    }

    fun approveAsPlayer(
        approvedMembership: Membership,
        reviewedByUserId: UserId,
        reviewedAt: Instant,
    ) {
        requirePendingReview(reviewedAt)
        require(approvedMembership.id != null) { "Approved membership must be persisted." }
        require(approvedMembership.userId == userId && approvedMembership.generationId == generationId) {
            "Approved membership must belong to the applicant and generation."
        }
        require(
            approvedMembership.joinedAs == MembershipEntryRole.PLAYER &&
                approvedMembership.status == MembershipStatus.PLAYER,
        ) { "Membership application approval must create a player membership." }
        require(approvedMembership.joinedAt <= reviewedAt) {
            "Approved membership join time must not be after review time."
        }

        status = MembershipApplicationStatus.APPROVED
        this.reviewedByUserId = reviewedByUserId
        this.reviewedAt = reviewedAt
        approvedMembershipId = approvedMembership.id
    }

    fun reject(
        reason: String,
        reviewedByUserId: UserId,
        reviewedAt: Instant,
    ) {
        require(reason.isNotBlank()) { "Membership application rejection reason must not be blank." }
        require(reason.length <= MAX_REJECTION_REASON_LENGTH) {
            "Membership application rejection reason must be $MAX_REJECTION_REASON_LENGTH characters or fewer."
        }
        requirePendingReview(reviewedAt)

        status = MembershipApplicationStatus.REJECTED
        this.reviewedByUserId = reviewedByUserId
        this.reviewedAt = reviewedAt
        rejectionReason = reason
    }

    private fun requirePendingReview(reviewedAt: Instant) {
        require(status == MembershipApplicationStatus.PENDING) { "Only a pending application can be reviewed." }
        require(reviewedAt >= submittedAt) { "Review time must not be before submission time." }
    }

    private fun validateState() {
        val currentReviewedAt = reviewedAt
        val currentRejectionReason = rejectionReason
        when (status) {
            MembershipApplicationStatus.PENDING -> require(
                reviewedByUserId == null && reviewedAt == null &&
                    rejectionReason == null && approvedMembershipId == null,
            ) { "A pending application must not have review details." }

            MembershipApplicationStatus.APPROVED -> require(
                reviewedByUserId != null && reviewedAt != null &&
                    rejectionReason == null && approvedMembershipId != null,
            ) { "An approved application must have approval details." }

            MembershipApplicationStatus.REJECTED -> require(
                reviewedByUserId != null && reviewedAt != null &&
                    !rejectionReason.isNullOrBlank() && approvedMembershipId == null,
            ) { "A rejected application must have rejection details." }
        }
        require(currentReviewedAt == null || currentReviewedAt >= submittedAt) {
            "Review time must not be before submission time."
        }
        require(currentRejectionReason == null || currentRejectionReason.length <= MAX_REJECTION_REASON_LENGTH) {
            "Membership application rejection reason must be $MAX_REJECTION_REASON_LENGTH characters or fewer."
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 100
        const val MAX_REJECTION_REASON_LENGTH = 2_000
    }
}
