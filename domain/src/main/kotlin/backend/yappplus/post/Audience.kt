package backend.yappplus.post

import backend.yappplus.user.CohortId
import backend.yappplus.user.UserId

@JvmInline
value class AudienceSetId(val value: Long) {
    init {
        require(value > 0) { "Audience set id must be positive." }
    }
}

enum class AudienceTargetScope {
    COHORT,
    GLOBAL,
}

enum class AudienceMembershipRole {
    PLAYER,
    OB,
    COMPLETED_MEMBER,
    DEFERRED,
    WITHDRAWN,
    ADMIN,
}

// ADMIN matches memberships with isAdmin=true. The other values match the current membership status.

data class AudienceRoleTarget(
    val scope: AudienceTargetScope,
    val role: AudienceMembershipRole,
)

data class AudienceUserTarget(
    val userId: UserId,
)

data class AudienceSet(
    val id: AudienceSetId? = null,
    val ownerCohortId: CohortId,
    val roleTargets: Set<AudienceRoleTarget> = emptySet(),
    val userTargets: Set<AudienceUserTarget> = emptySet(),
) {
    init {
        require(roleTargets.isNotEmpty() || userTargets.isNotEmpty()) {
            "Audience set must contain at least one target."
        }
    }
}
