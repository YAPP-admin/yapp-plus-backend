package backend.yappplus.auth.persistence

import backend.yappplus.member.application.StaffAccessPort
import backend.yappplus.member.application.StaffAuthorization
import backend.yappplus.user.AuthorityPrincipalType
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationAuthorityScope
import backend.yappplus.user.GenerationAuthorizationRequest
import backend.yappplus.user.persistence.GenerationAuthorityPolicyJpaRepository
import backend.yappplus.user.persistence.GenerationStaffJpaRepository
import backend.yappplus.user.persistence.UserGlobalAuthorityJpaRepository
import backend.yappplus.user.persistence.GenerationJpaRepository
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
internal class JpaGenerationAuthorityAdapter(
    private val sessionRepository: AuthSessionJpaRepository,
    private val staffRepository: GenerationStaffJpaRepository,
    private val globalAuthorityRepository: UserGlobalAuthorityJpaRepository,
    private val policyRepository: GenerationAuthorityPolicyJpaRepository,
    private val generationRepository: GenerationJpaRepository,
) : StaffAccessPort {
    override fun authorize(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): StaffAuthorization = runCatching {
        authorizeInternal(accessToken, now, request)
    }.getOrElse {
        StaffAuthorization.Forbidden
    }

    private fun authorizeInternal(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): StaffAuthorization {
        val session = validSession(accessToken, now) ?: return StaffAuthorization.Unauthorized
        val userId = session.userId
        if (globalAuthorityRepository.findActive(userId, GenerationAuthorityCode.SUPER_STAFF, now) != null) {
            val policy = policyRepository.findByPrincipalTypeAndGenerationScopeAndAuthority(
                AuthorityPrincipalType.SUPER_STAFF,
                GenerationAuthorityScope.ANY,
                request.requiredAuthority,
            )
            return if (policy?.enabled == true) StaffAuthorization.Authorized(userId) else StaffAuthorization.Forbidden
        }
        val targetGeneration = request.targetGenerationId
        val staffAssignments = staffRepository.findAllActive(userId, now)
        if (staffAssignments.isEmpty()) return StaffAuthorization.Forbidden
        // A generation-less endpoint cannot be safely evaluated for ordinary STAFF.
        // It is reserved for SUPER_STAFF.
        if (targetGeneration == null) return StaffAuthorization.Forbidden

        val target = generationRepository.findById(targetGeneration).orElse(null)
            ?: return StaffAuthorization.Forbidden
        val allGenerations = generationRepository.findAll()
        val previousGenerationIds = staffAssignments.mapNotNull { assignment ->
            val staffGeneration = allGenerations.firstOrNull { it.id == assignment.generationId } ?: return@mapNotNull null
            allGenerations
                .asSequence()
                .filter { it.activityStartedAt.isBefore(staffGeneration.activityStartedAt) }
                .maxByOrNull { it.activityStartedAt }
                ?.id
        }.toSet()
        val own = staffAssignments.any { it.generationId == targetGeneration }
        val previous = targetGeneration in previousGenerationIds
        val scope = when {
            own -> GenerationAuthorityScope.OWN
            previous -> GenerationAuthorityScope.PREVIOUS
            else -> return StaffAuthorization.Forbidden
        }
        val policy = policyRepository.findByPrincipalTypeAndGenerationScopeAndAuthority(
            AuthorityPrincipalType.GENERATION_STAFF,
            scope,
            request.requiredAuthority,
        )
        return if (policy?.enabled == true) StaffAuthorization.Authorized(userId) else StaffAuthorization.Forbidden
    }

    private fun validSession(accessToken: String, now: Instant) =
        sessionRepository.findByAccessTokenHash(sha256(accessToken))?.takeUnless {
            it.revokedAt != null || !it.accessExpiresAt.isAfter(now)
        }
}
