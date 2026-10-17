package backend.yappplus.auth.persistence

import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.AdminAuthorization
import backend.yappplus.user.AuthorityPrincipalType
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationAuthorityScope
import backend.yappplus.user.GenerationAuthorizationRequest
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.persistence.GenerationAuthorityPolicyJpaRepository
import backend.yappplus.user.persistence.GenerationStaffJpaRepository
import backend.yappplus.user.persistence.UserGlobalAuthorityJpaRepository
import backend.yappplus.user.persistence.MemberJpaRepository
import backend.yappplus.user.persistence.CohortJpaRepository
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
internal class JpaGenerationAuthorityAdapter(
    private val sessionRepository: AuthSessionJpaRepository,
    private val memberRepository: MemberJpaRepository,
    private val staffRepository: GenerationStaffJpaRepository,
    private val globalAuthorityRepository: UserGlobalAuthorityJpaRepository,
    private val policyRepository: GenerationAuthorityPolicyJpaRepository,
    private val cohortRepository: CohortJpaRepository,
) : AdminAccessPort {
    override fun authorize(accessToken: String, now: Instant): AdminAuthorization {
        val session = validSession(accessToken, now) ?: return AdminAuthorization.Unauthorized
        val userId = session.userId
        if (globalAuthorityRepository.findActive(userId, GenerationAuthorityCode.SUPER_STAFF, now) != null) {
            return AdminAuthorization.Authorized(userId)
        }
        return if (isLegacyAdmin(userId)) AdminAuthorization.Authorized(userId) else AdminAuthorization.Forbidden
    }

    override fun authorize(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): AdminAuthorization {
        val session = validSession(accessToken, now) ?: return AdminAuthorization.Unauthorized
        val userId = session.userId
        if (globalAuthorityRepository.findActive(userId, GenerationAuthorityCode.SUPER_STAFF, now) != null) {
            return AdminAuthorization.Authorized(userId)
        }

        val targetGeneration = request.targetGenerationId
        val staffAssignments = staffRepository.findAllActive(userId, now)
        if (staffAssignments.isEmpty()) return AdminAuthorization.Forbidden
        // A generation-less admin endpoint cannot be safely evaluated for ordinary STAFF.
        // It is reserved for SUPER_STAFF or the legacy compatibility path above.
        if (targetGeneration == null) return AdminAuthorization.Forbidden

        val target = cohortRepository.findById(targetGeneration).orElse(null)
            ?: return AdminAuthorization.Forbidden
        val allCohorts = cohortRepository.findAll()
        val previousGenerationIds = staffAssignments.mapNotNull { assignment ->
            val staffGeneration = allCohorts.firstOrNull { it.id == assignment.generationId } ?: return@mapNotNull null
            allCohorts
                .asSequence()
                .filter { it.activityStartedAt.isBefore(staffGeneration.activityStartedAt) }
                .maxByOrNull { it.activityStartedAt }
                ?.id
        }.toSet()
        val own = staffAssignments.any { it.generationId == targetGeneration }
        val previous = targetGeneration in previousGenerationIds
        val required = if (request.method.uppercase() == "GET" && !request.sensitive) {
            when {
                own -> GenerationAuthorityScope.OWN
                previous -> GenerationAuthorityScope.PREVIOUS
                else -> return AdminAuthorization.Forbidden
            }
        } else {
            GenerationAuthorityScope.OWN
        }
        val authority = request.requiredAuthority ?: if (request.method.uppercase() == "GET") {
            if (request.sensitive) GenerationAuthorityCode.GENERATION_SENSITIVE_READ else GenerationAuthorityCode.GENERATION_READ
        } else {
            GenerationAuthorityCode.GENERATION_WRITE
        }
        val principal = if (own || previous) {
            AuthorityPrincipalType.GENERATION_STAFF
        } else {
            return AdminAuthorization.Forbidden
        }
        val policy = policyRepository.findByPrincipalTypeAndGenerationScopeAndAuthority(principal, required, authority)
        return if (policy?.enabled == true) AdminAuthorization.Authorized(userId) else AdminAuthorization.Forbidden
    }

    private fun validSession(accessToken: String, now: Instant) =
        sessionRepository.findByAccessTokenHash(sha256(accessToken))?.takeUnless {
            it.revokedAt != null || !it.accessExpiresAt.isAfter(now)
        }

    private fun isLegacyAdmin(userId: Long): Boolean =
        memberRepository.findByUser_Id(userId)?.let {
            it.reviewStatus == MemberReviewStatus.APPROVED && it.role == MemberRole.ADMIN
        } == true
}
