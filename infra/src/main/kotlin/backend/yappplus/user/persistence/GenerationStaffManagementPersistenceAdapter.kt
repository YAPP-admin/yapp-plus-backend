package backend.yappplus.user.persistence

import backend.yappplus.member.application.GenerationStaffManagementPort
import backend.yappplus.member.application.GenerationStaffView
import backend.yappplus.member.application.GrantGenerationStaffCommand
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberNotFoundException
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
internal class GenerationStaffManagementPersistenceAdapter(
    private val staffRepository: GenerationStaffJpaRepository,
    private val userRepository: UserJpaRepository,
    private val cohortRepository: CohortJpaRepository,
    private val membershipRepository: MembershipJpaRepository,
) : GenerationStaffManagementPort {
    @Transactional
    override fun grant(command: GrantGenerationStaffCommand, grantedByUserId: Long, now: Instant): GenerationStaffView {
        val user = userRepository.findForUpdate(command.userId) ?: throw MemberNotFoundException(command.userId)
        val generation = cohortRepository.findById(command.generationId).orElseThrow {
            MemberConflictException("Generation was not found: ${command.generationId}")
        }
        if (membershipRepository.findByUser_IdAndCohort_Id(command.userId, command.generationId) != null) {
            throw MemberConflictException("A membership already exists for this generation.")
        }
        val existing = staffRepository.findByUserIdAndGenerationId(command.userId, command.generationId)
        if (existing != null && existing.revokedAt == null) {
            throw MemberConflictException("Generation staff assignment already exists.")
        }
        if (existing != null) {
            existing.grantedAt = now
            existing.grantedByUserId = grantedByUserId
            existing.revokedAt = null
            existing.revokedByUserId = null
            existing.updatedAt = now
            return staffRepository.save(existing).toView()
        }
        val saved = staffRepository.save(
            GenerationStaffJpaEntity(
                userId = requireNotNull(user.id),
                generationId = requireNotNull(generation.id),
                grantedAt = now,
                grantedByUserId = grantedByUserId,
            ),
        )
        return saved.toView()
    }

    @Transactional
    override fun revoke(userId: Long, generationId: Long, revokedByUserId: Long, now: Instant): GenerationStaffView {
        val staff = staffRepository.findByUserIdAndGenerationId(userId, generationId)
            ?: throw MemberNotFoundException(userId)
        if (staff.revokedAt != null) throw MemberConflictException("Generation staff assignment is already revoked.")
        staff.revokedAt = now
        staff.revokedByUserId = revokedByUserId
        staff.updatedAt = now
        return staffRepository.save(staff).toView()
    }
}

private fun GenerationStaffJpaEntity.toView(): GenerationStaffView = GenerationStaffView(
    id = requireNotNull(id),
    userId = userId,
    generationId = generationId,
    grantedAt = grantedAt,
    revokedAt = revokedAt,
)
