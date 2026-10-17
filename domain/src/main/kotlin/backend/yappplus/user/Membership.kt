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
}

enum class MembershipStatus {
    PLAYER,
    OB,
    COMPLETED_MEMBER,
    DEFERRED,
    WITHDRAWN,
}

data class MembershipStatusChange(
    val previousStatus: MembershipStatus,
    val changedStatus: MembershipStatus,
    val changedAt: Instant,
)

class Membership(
    val id: MembershipId? = null,
    val userId: UserId,
    val cohortId: CohortId,
    val joinedAs: MembershipEntryRole,
    status: MembershipStatus,
    isAdmin: Boolean = false,
    val joinedAt: Instant,
    statusChangedAt: Instant = joinedAt,
    withdrawnAt: Instant? = null,
) {
    var status: MembershipStatus = status
        private set

    var isAdmin: Boolean = isAdmin
        private set

    var statusChangedAt: Instant = statusChangedAt
        private set

    var withdrawnAt: Instant? = withdrawnAt
        private set

    init {
        require(!statusChangedAt.isBefore(joinedAt)) { "Status change time must not be before join time." }
        validateEntryRole(status)
        validateAdmin(status, isAdmin)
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

    @Deprecated("Use markAsCompletedMember")
    fun markAsAssociate(changedAt: Instant): MembershipStatusChange =
        markAsCompletedMember(changedAt)

    fun withdraw(changedAt: Instant): MembershipStatusChange =
        transitionTo(MembershipStatus.WITHDRAWN, changedAt)

    private fun transitionTo(nextStatus: MembershipStatus, changedAt: Instant): MembershipStatusChange {
        require(changedAt >= statusChangedAt) { "Status changes must be chronological." }
        require(nextStatus in ALLOWED_TRANSITIONS.getValue(status)) {
            "Membership status cannot change from $status to $nextStatus."
        }
        validateEntryRole(nextStatus)

        val previousStatus = status
        status = nextStatus
        statusChangedAt = changedAt

        if (nextStatus == MembershipStatus.WITHDRAWN) {
            isAdmin = false
            withdrawnAt = changedAt
        }

        return MembershipStatusChange(previousStatus, nextStatus, changedAt)
    }

    fun grantAdmin() {
        validateAdmin(status, true)
        isAdmin = true
    }

    fun revokeAdmin() {
        isAdmin = false
    }

    private fun validateEntryRole(targetStatus: MembershipStatus) {
        require(joinedAs != MembershipEntryRole.OB || targetStatus in OB_ENTRY_STATUSES) {
            "A member who joined as OB must remain OB unless withdrawn."
        }
    }

    private fun validateAdmin(targetStatus: MembershipStatus, admin: Boolean) {
        require(!admin || targetStatus == MembershipStatus.OB) { "Only OB members can be admins." }
    }

    private fun validateWithdrawal(targetStatus: MembershipStatus, targetWithdrawnAt: Instant?) {
        require((targetStatus == MembershipStatus.WITHDRAWN) == (targetWithdrawnAt != null)) {
            "Withdrawn time must be present only for withdrawn memberships."
        }
    }

    private companion object {
        val OB_ENTRY_STATUSES = setOf(MembershipStatus.OB, MembershipStatus.WITHDRAWN)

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
            MembershipStatus.WITHDRAWN to emptySet(),
        )
    }
}
