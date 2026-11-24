package backend.yappplus.user

import java.time.Instant

@JvmInline
value class MembershipId(val value: Long) {
    init {
        require(value > 0) { "Membership id must be positive." }
    }
}

enum class MembershipEntryRole {
    PLAYER,
    OB,
    STAFF,
}

enum class MembershipStatus {
    PLAYER,
    OB,
    COMPLETED_MEMBER,
    DEFERRED,
    STAFF,
    WITHDRAWN,
}

data class MembershipStatusChange(
    val previousStatus: MembershipStatus,
    val changedStatus: MembershipStatus,
    val changedAt: Instant,
)

data class MembershipCorrection(
    val previousPosition: Position?,
    val position: Position?,
    val previousStatus: MembershipStatus,
    val status: MembershipStatus,
)

class Membership(
    val id: MembershipId? = null,
    val userId: UserId,
    val generationId: GenerationId,
    val joinedAs: MembershipEntryRole,
    status: MembershipStatus,
    position: Position? = null,
    val joinedAt: Instant,
    statusChangedAt: Instant = joinedAt,
    withdrawnAt: Instant? = null,
) {
    var position: Position? = position
        private set
    var status: MembershipStatus = status
        private set

    var statusChangedAt: Instant = statusChangedAt
        private set

    var withdrawnAt: Instant? = withdrawnAt
        private set

    init {
        require(!statusChangedAt.isBefore(joinedAt)) { "Status change time must not be before join time." }
        validateWithdrawal(status, withdrawnAt)
    }

    fun promoteToOb(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.OB, changedAt)

    fun defer(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.DEFERRED, changedAt)

    fun resumeAsPlayer(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.PLAYER, changedAt)

    fun markAsCompletedMember(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.COMPLETED_MEMBER, changedAt)

    fun withdraw(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.WITHDRAWN, changedAt)

    /** Staff correction changes the current record without rewriting the original entry role. */
    fun correct(position: Position?, status: MembershipStatus, changedAt: Instant): MembershipCorrection {
        require(this.status != MembershipStatus.WITHDRAWN && status != MembershipStatus.WITHDRAWN) {
            "Withdrawn memberships cannot be corrected."
        }
        val previousPosition = this.position
        val previousStatus = this.status
        if (previousStatus != status) {
            require(changedAt > statusChangedAt) { "Status changes must be chronological." }
            this.status = status
            statusChangedAt = changedAt
        }
        this.position = position
        return MembershipCorrection(previousPosition, position, previousStatus, status)
    }

    private fun transitionTo(nextStatus: MembershipStatus, changedAt: Instant): MembershipStatusChange {
        require(changedAt >= statusChangedAt) { "Status changes must be chronological." }
        require(nextStatus in ALLOWED_TRANSITIONS.getValue(status)) {
            "Membership status cannot change from $status to $nextStatus."
        }

        val previousStatus = status
        status = nextStatus
        statusChangedAt = changedAt

        if (nextStatus == MembershipStatus.WITHDRAWN) {
            withdrawnAt = changedAt
        }

        return MembershipStatusChange(previousStatus, nextStatus, changedAt)
    }

    private fun validateWithdrawal(targetStatus: MembershipStatus, targetWithdrawnAt: Instant?) {
        require((targetStatus == MembershipStatus.WITHDRAWN) == (targetWithdrawnAt != null)) {
            "Withdrawn time must be present only for withdrawn memberships."
        }
    }

    private companion object {
        val ALLOWED_TRANSITIONS = mapOf(
            MembershipStatus.PLAYER to setOf(
                MembershipStatus.OB,
                MembershipStatus.COMPLETED_MEMBER,
                MembershipStatus.DEFERRED,
                MembershipStatus.WITHDRAWN,
            ),
            MembershipStatus.DEFERRED to setOf(
                MembershipStatus.PLAYER,
                MembershipStatus.OB,
                MembershipStatus.COMPLETED_MEMBER,
                MembershipStatus.WITHDRAWN,
            ),
            MembershipStatus.COMPLETED_MEMBER to setOf(
                MembershipStatus.OB,
                MembershipStatus.WITHDRAWN,
            ),
            MembershipStatus.OB to setOf(MembershipStatus.WITHDRAWN),
            MembershipStatus.STAFF to setOf(MembershipStatus.WITHDRAWN),
            MembershipStatus.WITHDRAWN to emptySet(),
        )
    }
}
