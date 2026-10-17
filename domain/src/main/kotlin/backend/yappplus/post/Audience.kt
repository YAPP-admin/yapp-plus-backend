package backend.yappplus.post

import backend.yappplus.user.GenerationId
import backend.yappplus.user.Position
import backend.yappplus.user.UserId

@JvmInline
value class AudienceSetId(val value: Long) {
    init {
        require(value > 0) { "Audience set id must be positive." }
    }
}

enum class AudienceGroup {
    ALL_USERS,
    PLAYER,
    COMPLETED_MEMBER,
    OB,
}

sealed interface PostAudience

data class GroupAudience(
    val target: AudienceGroup,
) : PostAudience

data class AssignmentAudience(
    val positions: Set<Position>,
) : PostAudience {
    init {
        require(positions.isNotEmpty()) { "Assignment audience must contain at least one position." }
    }
}

enum class AudienceTargetScope {
    GENERATION,
    GLOBAL,
}

enum class AudienceMembershipRole {
    PLAYER,
    OB,
    COMPLETED_MEMBER,
    DEFERRED,
    WITHDRAWN,
}

data class AudienceRoleTarget(
    val scope: AudienceTargetScope,
    val role: AudienceMembershipRole,
)

data class AudienceStaffTarget(
    val scope: AudienceTargetScope,
)

data class AudienceUserTarget(
    val userId: UserId,
)

data class AudienceSet(
    val id: AudienceSetId? = null,
    val ownerGenerationId: GenerationId,
    val roleTargets: Set<AudienceRoleTarget> = emptySet(),
    val staffTargets: Set<AudienceStaffTarget> = emptySet(),
    val userTargets: Set<AudienceUserTarget> = emptySet(),
) {
    init {
        require(roleTargets.isNotEmpty() || staffTargets.isNotEmpty() || userTargets.isNotEmpty()) {
            "Audience set must contain at least one target."
        }
    }
}
