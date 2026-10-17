package backend.yappplus.user

import java.time.Instant

@JvmInline
value class GenerationStaffId(val value: Long) {
    init {
        require(value > 0) { "Generation staff id must be positive." }
    }
}

/** A user's operational authority for one generation. It is intentionally not a MembershipRole. */
class GenerationStaff(
    val id: GenerationStaffId? = null,
    val userId: UserId,
    val generationId: Long,
    val grantedAt: Instant,
    grantedByUserId: UserId,
    revokedAt: Instant? = null,
    revokedByUserId: UserId? = null,
) {
    var revokedAt: Instant? = revokedAt
        private set

    var revokedByUserId: UserId? = revokedByUserId
        private set

    val grantedByUserId: UserId = grantedByUserId

    init {
        require(generationId > 0) { "Generation id must be positive." }
        require(revokedAt == null || !revokedAt.isBefore(grantedAt)) {
            "Revoked time must not be before granted time."
        }
        require((revokedAt == null) == (revokedByUserId == null)) {
            "Revocation details must be provided together."
        }
    }

    fun revoke(revokedBy: UserId, at: Instant) {
        require(at >= grantedAt) { "Revoked time must not be before granted time." }
        require(revokedAt == null) { "Generation staff assignment is already revoked." }
        revokedAt = at
        revokedByUserId = revokedBy
    }

    fun isActiveAt(now: Instant): Boolean = revokedAt == null || revokedAt!!.isAfter(now)
}

enum class GenerationAuthorityCode {
    SUPER_STAFF,
    GENERATION_READ,
    GENERATION_SENSITIVE_READ,
    GENERATION_WRITE,
    STAFF_MANAGE,
}

enum class GenerationAuthorityScope {
    OWN,
    PREVIOUS,
    ANY,
}

enum class AuthorityPrincipalType {
    GENERATION_STAFF,
    SUPER_STAFF,
}

data class GenerationAuthorityPolicy(
    val principalType: AuthorityPrincipalType,
    val scope: GenerationAuthorityScope,
    val authority: GenerationAuthorityCode,
    val enabled: Boolean,
)

data class GenerationAuthorizationRequest(
    val targetGenerationId: Long?,
    val method: String,
    val sensitive: Boolean = false,
    val requiredAuthority: GenerationAuthorityCode? = null,
)
