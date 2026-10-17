package backend.yappplus.user.persistence

import backend.yappplus.member.application.ApproveMemberCommand
import backend.yappplus.member.application.InvalidMemberApprovalException
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalType
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberDetailView
import backend.yappplus.member.application.PendingMemberPage
import backend.yappplus.member.application.PendingMemberView
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.member.application.RosterCandidateView
import backend.yappplus.user.CohortRosterEntryStatus
import backend.yappplus.user.Member
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
internal class MemberApprovalPersistenceAdapter(
    private val memberRepository: MemberJpaRepository,
    private val reviewHistoryRepository: MemberReviewHistoryJpaRepository,
    private val userRepository: UserJpaRepository,
    private val cohortRepository: CohortJpaRepository,
    private val rosterRepository: CohortRosterEntryJpaRepository,
    private val membershipRepository: MembershipJpaRepository,
) : MemberApprovalPort {
    @Transactional(readOnly = true)
    override fun findPending(pageSize: Int, cursor: Long?): PendingMemberPage {
        val rows = memberRepository.findPending(MemberReviewStatus.PENDING, cursor, PageRequest.of(0, pageSize + 1))
        val hasNext = rows.size > pageSize
        val items = rows.take(pageSize).map { it.toPendingView() }
        return PendingMemberPage(items, items.lastOrNull()?.memberId?.toString().takeIf { hasNext })
    }

    @Transactional(readOnly = true)
    override fun findDetail(memberId: MemberId): MemberDetailView? =
        memberRepository.findById(memberId.value).orElse(null)?.toDetailView(membershipRepository)

    @Transactional(readOnly = true)
    override fun findRosterCandidates(memberId: MemberId, cohortId: Long): List<RosterCandidateView> {
        val member = memberRepository.findById(memberId.value).orElse(null) ?: return emptyList()
        return rosterRepository.findByCohortIdAndNameAndPhoneNumberAndStatus(
            cohortId = cohortId,
            name = member.user.name.trim(),
            phoneNumber = member.user.phoneNumber,
            status = CohortRosterEntryStatus.AVAILABLE,
        ).map { entry ->
            RosterCandidateView(
                rosterEntryId = requireNotNull(entry.id),
                name = entry.name,
                phoneNumber = entry.phoneNumber,
                cohortId = entry.cohortId,
                position = entry.position,
            )
        }
    }

    @Transactional
    override fun approve(command: ApproveMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView {
        val entity = memberRepository.findForUpdate(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        if (entity.reviewStatus != MemberReviewStatus.PENDING) {
            throw MemberConflictException("Member has already been reviewed.")
        }
        if (command.role == MemberRole.ADMIN) {
            throw InvalidMemberApprovalException("ADMIN approval is no longer supported; grant GenerationStaff separately.")
        }

        val member = Member(
            id = MemberId(requireNotNull(entity.id)),
            userId = UserId(requireNotNull(entity.user.id)),
        )
        val cohortId: Long?
        val position: Position?
        when (command.approvalType) {
            MemberApprovalType.ROSTER -> {
                val rosterEntryId = command.rosterEntryId
                    ?: throw InvalidMemberApprovalException("rosterEntryId is required for roster approval.")
                val roster = rosterRepository.findForUpdate(rosterEntryId)
                    ?: throw InvalidMemberApprovalException("Roster entry was not found: $rosterEntryId")
                if (roster.status != CohortRosterEntryStatus.AVAILABLE) {
                    throw MemberConflictException("Roster entry is not available.")
                }
                if (roster.name.trim() != entity.user.name.trim() || roster.phoneNumber != entity.user.phoneNumber) {
                    throw InvalidMemberApprovalException("Roster entry does not match the member.")
                }
                cohortId = roster.cohortId
                position = roster.position ?: command.position
                roster.status = CohortRosterEntryStatus.MATCHED
                roster.matchedAt = now
                rosterRepository.save(roster)
            }

            MemberApprovalType.MANUAL -> {
                if (command.rosterEntryId != null) {
                    throw InvalidMemberApprovalException("rosterEntryId is not allowed for manual approval.")
                }
                if (command.role == MemberRole.PLAYER && command.cohortId == null) {
                    throw InvalidMemberApprovalException("cohortId is required for PLAYER approval.")
                }
                cohortId = command.cohortId
                position = command.position
                command.phoneNumber?.let { phone ->
                    PhoneNumber(phone)
                    val duplicate = userRepository.findByPhoneNumber(phone)
                    if (duplicate != null && duplicate.id != entity.user.id) {
                        throw MemberConflictException("Phone number is already used by another user.")
                    }
                    entity.user.phoneNumber = phone
                }
            }
        }

        member.approve(command.role, position, UserId(reviewerUserId), now)
        entity.reviewStatus = member.reviewStatus
        entity.role = member.role
        entity.position = member.position
        entity.reviewedByUserId = reviewerUserId
        entity.reviewedAt = now
        entity.updatedAt = now

        val cohort = cohortId?.let { cohortRepository.findById(it).orElseThrow {
            InvalidMemberApprovalException("Cohort was not found: $it")
        } }
        if (cohort != null) {
            userRepository.findForUpdate(requireNotNull(entity.user.id))
            val existing = membershipRepository.findByMember_IdAndCohort_Id(requireNotNull(entity.id), requireNotNull(cohort.id))
            if (existing != null) throw MemberConflictException("Membership already exists for this cohort.")
            val (joinedAs, status, isAdmin) = when (command.role) {
                MemberRole.PLAYER -> Triple(MembershipEntryRole.PLAYER, MembershipStatus.PLAYER, false)
                MemberRole.OB -> Triple(MembershipEntryRole.OB, MembershipStatus.OB, false)
                MemberRole.ADMIN -> Triple(MembershipEntryRole.OB, MembershipStatus.OB, true)
            }
            membershipRepository.save(
                MembershipJpaEntity(
                    user = entity.user,
                    member = entity,
                    cohort = cohort,
                    joinedAs = joinedAs,
                    status = status,
                    isAdmin = isAdmin,
                    joinedAt = now,
                    statusChangedAt = now,
                ),
            )
        }

        reviewHistoryRepository.save(
            MemberReviewHistoryJpaEntity(
                memberId = requireNotNull(entity.id),
                eventType = if (command.approvalType == MemberApprovalType.ROSTER) {
                    "APPROVED_WITH_ROSTER"
                } else {
                    "APPROVED_MANUALLY"
                },
                reviewedByUserId = reviewerUserId,
                role = command.role,
                position = position,
                cohortId = cohortId,
                rosterEntryId = command.rosterEntryId,
                createdAt = now,
            ),
        )
        return entity.toDetailView(membershipRepository)
    }

    @Transactional
    override fun reject(command: RejectMemberCommand, reviewerUserId: Long, now: Instant): MemberDetailView {
        val entity = memberRepository.findForUpdate(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        if (entity.reviewStatus != MemberReviewStatus.PENDING) {
            throw MemberConflictException("Member has already been reviewed.")
        }
        val member = Member(
            id = MemberId(requireNotNull(entity.id)),
            userId = UserId(requireNotNull(entity.user.id)),
        )
        member.reject(command.reason, UserId(reviewerUserId), now)
        entity.reviewStatus = member.reviewStatus
        entity.reviewedByUserId = reviewerUserId
        entity.reviewedAt = now
        entity.rejectionReason = member.rejectionReason
        entity.updatedAt = now
        reviewHistoryRepository.save(
            MemberReviewHistoryJpaEntity(
                memberId = requireNotNull(entity.id),
                eventType = "REJECTED",
                reviewedByUserId = reviewerUserId,
                rejectionReason = command.reason,
                createdAt = now,
            ),
        )
        return entity.toDetailView(membershipRepository)
    }
}

private fun MemberJpaEntity.toPendingView(): PendingMemberView = PendingMemberView(
    memberId = requireNotNull(id),
    userId = requireNotNull(user.id),
    name = user.name,
    phoneNumber = user.phoneNumber,
    signedUpAt = createdAt,
)

private fun MemberJpaEntity.toDetailView(membershipRepository: MembershipJpaRepository): MemberDetailView =
    MemberDetailView(
        memberId = requireNotNull(id),
        userId = requireNotNull(user.id),
        name = user.name,
        phoneNumber = user.phoneNumber,
        signedUpAt = createdAt,
        reviewStatus = reviewStatus,
        role = role,
        position = position,
        cohortIds = id?.let { membershipRepository.findByMember_Id(it).mapNotNull { membership -> membership.cohort.id } }
            ?: emptyList(),
        rejectionReason = rejectionReason,
    )
