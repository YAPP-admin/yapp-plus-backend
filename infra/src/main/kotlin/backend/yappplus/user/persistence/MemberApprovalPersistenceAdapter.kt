package backend.yappplus.user.persistence

import backend.yappplus.member.application.ApproveMemberCommand
import backend.yappplus.member.application.InvalidMemberApprovalException
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalType
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberDetailView
import backend.yappplus.member.application.MemberMembershipView
import backend.yappplus.member.application.MemberListCursor
import backend.yappplus.member.application.MemberApprovalQueryUnavailableException
import backend.yappplus.member.application.PendingMemberPage
import backend.yappplus.member.application.PendingMemberView
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.member.application.RosterCandidateView
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationRosterEntryStatus
import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Member
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Membership
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import org.springframework.data.domain.PageRequest
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
internal class MemberApprovalPersistenceAdapter(
    private val memberRepository: MemberJpaRepository,
    private val reviewHistoryRepository: MemberReviewHistoryJpaRepository,
    private val userRepository: UserJpaRepository,
    private val generationRepository: GenerationJpaRepository,
    private val rosterRepository: GenerationRosterEntryJpaRepository,
    private val membershipRepository: MembershipJpaRepository,
    private val membershipStatusHistoryRepository: MembershipStatusHistoryJpaRepository,
) : MemberApprovalPort {
    @Transactional(readOnly = true)
    override fun findPending(pageSize: Int, status: MemberReviewStatus?, cursor: MemberListCursor?): PendingMemberPage = try {
        val statuses = status?.let(::listOf) ?: listOf(MemberReviewStatus.PENDING, MemberReviewStatus.REJECTED)
        val rows = memberRepository.findPending(
            statuses, cursor != null, cursor?.createdAt ?: Instant.EPOCH, cursor?.memberId ?: 0L,
            PageRequest.of(0, pageSize + 1),
        )
        val hasNext = rows.size > pageSize
        val items = rows.take(pageSize).map { it.toPendingView() }
        val nextCursor = rows.getOrNull(pageSize - 1)?.takeIf { hasNext }
            ?.let { MemberListCursor(it.createdAt, requireNotNull(it.id)).encode(status) }
        PendingMemberPage(items, nextCursor)
    } catch (exception: DataAccessException) {
        throw MemberApprovalQueryUnavailableException()
    }

    @Transactional(readOnly = true)
    override fun findCursorAnchor(memberId: Long): MemberListCursor? = try {
        memberRepository.findById(memberId).orElse(null)?.let { MemberListCursor(it.createdAt, memberId) }
    } catch (exception: DataAccessException) {
        throw MemberApprovalQueryUnavailableException()
    }

    @Transactional(readOnly = true)
    override fun findDetail(memberId: MemberId): MemberDetailView? =
        memberRepository.findById(memberId.value).orElse(null)?.toDetailView(membershipRepository)

    @Transactional(readOnly = true)
    override fun findRosterCandidates(memberId: MemberId, generationId: Long): List<RosterCandidateView> {
        val member = memberRepository.findById(memberId.value).orElse(null) ?: return emptyList()
        if (member.user.deletedAt != null) return emptyList()
        return rosterRepository.findByGenerationIdAndNameAndPhoneNumberAndStatus(
            generationId = generationId,
            name = requireNotNull(member.user.name).trim(),
            phoneNumber = requireNotNull(member.user.phoneNumber),
            status = GenerationRosterEntryStatus.AVAILABLE,
        ).map { entry ->
            RosterCandidateView(
                rosterEntryId = requireNotNull(entry.id),
                name = entry.name,
                phoneNumber = entry.phoneNumber,
                generationId = entry.generationId,
                position = entry.position,
                role = entry.rosterRole,
            )
        }
    }

    @Transactional
    override fun approve(command: ApproveMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView {
        val selectedStatus = command.selectedMembershipStatus ?: when (command.role) {
            MemberRole.PLAYER -> MembershipStatus.PLAYER
            MemberRole.OB -> MembershipStatus.OB
        }
        if (selectedStatus !in APPROVAL_STATUSES ||
            (command.role == MemberRole.OB) != (selectedStatus == MembershipStatus.OB)) {
            throw InvalidMemberApprovalException("Approval role and selected membership status do not match.")
        }
        val userId = memberRepository.findUserId(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        val user = userRepository.findForUpdate(userId)
            ?: throw MemberConflictException("Member account is unavailable.")
        if (user.deletedAt != null) throw MemberConflictException("Member account has been withdrawn.")
        val entity = memberRepository.findForUpdate(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        if (entity.user.id != user.id) throw MemberConflictException("Member account changed during approval.")
        if (entity.reviewStatus != MemberReviewStatus.PENDING) {
            throw MemberConflictException("Member has already been reviewed.")
        }
        val member = Member(
            id = MemberId(requireNotNull(entity.id)),
            userId = UserId(requireNotNull(entity.user.id)),
        )
        val generationId: Long?
        val position: Position?
        var rosterRoleSnapshot: GenerationRosterRole? = null
        when (command.approvalType) {
            MemberApprovalType.ROSTER -> {
                val rosterEntryId = command.rosterEntryId
                    ?: throw InvalidMemberApprovalException("rosterEntryId is required for roster approval.")
                val roster = rosterRepository.findForUpdate(rosterEntryId)
                    ?: throw InvalidMemberApprovalException("Roster entry was not found: $rosterEntryId")
                if (roster.status != GenerationRosterEntryStatus.AVAILABLE) {
                    throw MemberConflictException("Roster entry is not available.")
                }
                if (roster.name?.trim() != requireNotNull(entity.user.name).trim() || roster.phoneNumber != entity.user.phoneNumber) {
                    throw InvalidMemberApprovalException("Roster entry does not match the member.")
                }
                generationId = roster.generationId
                position = roster.position ?: command.position
                rosterRoleSnapshot = roster.rosterRole
                roster.status = GenerationRosterEntryStatus.MATCHED
                roster.matchedAt = now
                rosterRepository.save(roster)
            }

            MemberApprovalType.MANUAL -> {
                if (command.rosterEntryId != null) {
                    throw InvalidMemberApprovalException("rosterEntryId is not allowed for manual approval.")
                }
                if (selectedStatus != MembershipStatus.OB && command.generationId == null) {
                    throw InvalidMemberApprovalException("generationId is required for this approval status.")
                }
                if (command.generationId == null && command.position != null) {
                    throw InvalidMemberApprovalException("generationId is required when position is provided.")
                }
                generationId = command.generationId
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

        member.approve(command.role, StaffId(reviewerStaffId), now)
        entity.reviewStatus = member.reviewStatus
        entity.reviewSource = member.reviewSource
        entity.role = member.role
        entity.reviewedByStaffId = reviewerStaffId
        entity.reviewedAt = now
        entity.updatedAt = now

        val generation = generationId?.let { generationRepository.findById(it).orElseThrow {
            InvalidMemberApprovalException("Generation was not found: $it")
        } }
        if (generation != null) {
            val existing = membershipRepository.findByMember_IdAndGeneration_Id(requireNotNull(entity.id), requireNotNull(generation.id))
            if (existing != null) throw MemberConflictException("Membership already exists for this generation.")
            val (joinedAs, initialStatus) = when (command.role) {
                MemberRole.PLAYER -> MembershipEntryRole.PLAYER to MembershipStatus.PLAYER
                MemberRole.OB -> MembershipEntryRole.OB to MembershipStatus.OB
            }
            val membership = membershipRepository.saveAndFlush(
                MembershipJpaEntity(
                    user = entity.user,
                    member = entity,
                    generation = generation,
                    joinedAs = joinedAs,
                    status = initialStatus,
                    position = position,
                    team = null,
                    joinedAt = now,
                    statusChangedAt = now,
                ),
            )
            if (selectedStatus != initialStatus) {
                val domainMembership = Membership(
                    userId = UserId(requireNotNull(entity.user.id)),
                    generationId = GenerationId(requireNotNull(generation.id)),
                    joinedAs = joinedAs,
                    status = initialStatus,
                    position = position,
                    joinedAt = now,
                )
                val change = when (selectedStatus) {
                    MembershipStatus.COMPLETED_MEMBER -> domainMembership.markAsCompletedMember(now)
                    MembershipStatus.DEFERRED -> domainMembership.defer(now)
                    else -> throw InvalidMemberApprovalException("Unsupported approval status transition.")
                }
                membership.status = change.changedStatus
                membership.statusChangedAt = change.changedAt
                membershipStatusHistoryRepository.save(
                    MembershipStatusHistoryJpaEntity(
                        membership = membership,
                        previousStatus = change.previousStatus,
                        changedStatus = change.changedStatus,
                        changedAt = change.changedAt,
                    ),
                )
            }
        }

        reviewHistoryRepository.save(
            MemberReviewHistoryJpaEntity(
                memberId = requireNotNull(entity.id),
                eventType = if (command.approvalType == MemberApprovalType.ROSTER) {
                    "APPROVED_WITH_ROSTER"
                } else {
                    "APPROVED_MANUALLY"
                },
                reviewedByStaffId = reviewerStaffId,
                reviewSource = member.reviewSource,
                role = command.role,
                rosterRoleSnapshot = rosterRoleSnapshot,
                selectedMembershipStatus = selectedStatus,
                position = position,
                generationId = generationId,
                rosterEntryId = command.rosterEntryId,
                createdAt = now,
            ),
        )
        return entity.toDetailView(membershipRepository)
    }

    private companion object {
        val APPROVAL_STATUSES = setOf(
            MembershipStatus.PLAYER, MembershipStatus.OB,
            MembershipStatus.COMPLETED_MEMBER, MembershipStatus.DEFERRED,
        )
    }

    @Transactional
    override fun reject(command: RejectMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView {
        val userId = memberRepository.findUserId(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        val user = userRepository.findForUpdate(userId)
            ?: throw MemberConflictException("Member account is unavailable.")
        if (user.deletedAt != null) throw MemberConflictException("Member account has been withdrawn.")
        val entity = memberRepository.findForUpdate(command.memberId.value)
            ?: throw InvalidMemberApprovalException("Member was not found: ${command.memberId.value}")
        if (entity.user.id != user.id) throw MemberConflictException("Member account changed during review.")
        if (entity.reviewStatus != MemberReviewStatus.PENDING) {
            throw MemberConflictException("Member has already been reviewed.")
        }
        val member = Member(
            id = MemberId(requireNotNull(entity.id)),
            userId = UserId(requireNotNull(entity.user.id)),
        )
        member.reject(command.reason, StaffId(reviewerStaffId), now)
        entity.reviewStatus = member.reviewStatus
        entity.reviewSource = member.reviewSource
        entity.reviewedByStaffId = reviewerStaffId
        entity.reviewedAt = now
        entity.rejectionReason = member.rejectionReason
        entity.updatedAt = now
        reviewHistoryRepository.save(
            MemberReviewHistoryJpaEntity(
                memberId = requireNotNull(entity.id),
                eventType = "REJECTED",
                reviewedByStaffId = reviewerStaffId,
                reviewSource = member.reviewSource,
                rejectionReason = member.rejectionReason,
                createdAt = now,
            ),
        )
        return entity.toDetailView(membershipRepository)
    }
}

private fun MemberJpaEntity.toPendingView(): PendingMemberView = PendingMemberView(
    memberId = requireNotNull(id),
    userId = requireNotNull(user.id),
    name = requireNotNull(user.name),
    phoneNumber = requireNotNull(user.phoneNumber),
    signedUpAt = createdAt,
    reviewStatus = reviewStatus,
)

private fun MemberJpaEntity.toDetailView(membershipRepository: MembershipJpaRepository): MemberDetailView =
    MemberDetailView(
        memberId = requireNotNull(id),
        userId = requireNotNull(user.id),
        name = user.name,
        phoneNumber = user.phoneNumber,
    accountDeleted = user.deletedAt != null,
        signedUpAt = createdAt,
        reviewStatus = reviewStatus,
        role = role,
        memberships = id?.let { memberId ->
            membershipRepository.findByMember_IdOrderByGeneration_IdAsc(memberId).map { membership ->
                MemberMembershipView(
                    generationId = requireNotNull(membership.generation.id),
                    joinedAs = membership.joinedAs,
                    status = membership.status,
                    position = membership.position,
                )
            }
        } ?: emptyList(),
        rejectionReason = rejectionReason,
    )
