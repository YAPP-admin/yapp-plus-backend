package backend.yappplus.auth.persistence

import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterEntryStatus
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Member
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewSource
import backend.yappplus.user.MemberRole
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.persistence.GenerationJpaRepository
import backend.yappplus.user.persistence.GenerationRosterEntryJpaRepository
import backend.yappplus.user.persistence.MemberJpaRepository
import backend.yappplus.user.persistence.MemberReviewHistoryJpaEntity
import backend.yappplus.user.persistence.MemberReviewHistoryJpaRepository
import backend.yappplus.user.persistence.MembershipJpaEntity
import backend.yappplus.user.persistence.MembershipJpaRepository
import backend.yappplus.user.persistence.MembershipStatusHistoryJpaEntity
import backend.yappplus.user.persistence.MembershipStatusHistoryJpaRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId

@Component
internal class RegistrationAutoApproval(
    private val jdbc: JdbcTemplate,
    private val members: MemberJpaRepository,
    private val generations: GenerationJpaRepository,
    private val rosters: GenerationRosterEntryJpaRepository,
    private val memberships: MembershipJpaRepository,
    private val statusHistories: MembershipStatusHistoryJpaRepository,
    private val reviews: MemberReviewHistoryJpaRepository,
) {
    fun approveIfMatched(userId: Long, name: String, phoneNumber: String, now: Instant): Boolean {
        val today = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
        val activeIds = jdbc.queryForList(
            "SELECT id FROM generations WHERE activity_started_at <= ? AND activity_ended_at >= ? ORDER BY id",
            Long::class.java, today, today,
        )
        if (activeIds.size != 1) return false
        val generationId = requireNotNull(activeIds.single())
        val roster = rosters.findMatchingPhoneForUpdate(generationId, phoneNumber, GenerationRosterEntryStatus.AVAILABLE)
            ?: return false
        // V30 permits NULL on anonymized legacy rows despite the Kotlin JPA field type.
        if (roster.name?.trim() != name.trim() || roster.position == null || roster.rosterRole == null) return false

        val memberEntity = members.findByUser_Id(userId) ?: error("New user is missing a member.")
        val member = Member(id = MemberId(requireNotNull(memberEntity.id)), userId = UserId(userId))
        val selectedStatus = when (requireNotNull(roster.rosterRole)) {
            GenerationRosterRole.PLAYER -> MembershipStatus.PLAYER
            GenerationRosterRole.OB -> MembershipStatus.OB
            GenerationRosterRole.COMPLETED_MEMBER -> MembershipStatus.COMPLETED_MEMBER
            GenerationRosterRole.DEFERRED -> MembershipStatus.DEFERRED
        }
        val role = if (selectedStatus == MembershipStatus.OB) MemberRole.OB else MemberRole.PLAYER
        member.approveAutomatically(role, now)
        memberEntity.reviewStatus = member.reviewStatus
        memberEntity.reviewSource = member.reviewSource
        memberEntity.role = member.role
        memberEntity.reviewedByStaffId = null
        memberEntity.reviewedAt = now
        memberEntity.updatedAt = now

        val generation = generations.findById(generationId).orElseThrow()
        val joinedAs = if (role == MemberRole.OB) MembershipEntryRole.OB else MembershipEntryRole.PLAYER
        val initialStatus = if (role == MemberRole.OB) MembershipStatus.OB else MembershipStatus.PLAYER
        val membership = memberships.saveAndFlush(
            MembershipJpaEntity(
                user = memberEntity.user,
                member = memberEntity,
                generation = generation,
                joinedAs = joinedAs,
                status = initialStatus,
                position = roster.position,
                joinedAt = now,
                statusChangedAt = now,
            ),
        )
        if (selectedStatus != initialStatus) {
            val domainMembership = Membership(
                userId = UserId(userId), generationId = GenerationId(generationId), joinedAs = joinedAs,
                status = initialStatus, position = roster.position, joinedAt = now,
            )
            val change = when (selectedStatus) {
                MembershipStatus.COMPLETED_MEMBER -> domainMembership.markAsCompletedMember(now)
                MembershipStatus.DEFERRED -> domainMembership.defer(now)
                else -> error("Unsupported automatic membership transition.")
            }
            membership.status = change.changedStatus
            membership.statusChangedAt = change.changedAt
            statusHistories.save(
                MembershipStatusHistoryJpaEntity(
                    membership = membership, previousStatus = change.previousStatus,
                    changedStatus = change.changedStatus, changedAt = now,
                ),
            )
        }
        roster.status = GenerationRosterEntryStatus.MATCHED
        roster.matchedAt = now
        reviews.save(
            MemberReviewHistoryJpaEntity(
                memberId = requireNotNull(memberEntity.id), eventType = "AUTO_APPROVED_WITH_ROSTER",
                reviewSource = MemberReviewSource.AUTOMATIC, role = role,
                rosterRoleSnapshot = roster.rosterRole, selectedMembershipStatus = selectedStatus,
                position = roster.position, generationId = generationId, rosterEntryId = requireNotNull(roster.id),
                createdAt = now,
            ),
        )
        return true
    }

    fun recordPending(userId: Long, now: Instant) {
        val memberId = requireNotNull(members.findByUser_Id(userId)?.id)
        reviews.save(MemberReviewHistoryJpaEntity(memberId = memberId, eventType = "QUEUED_AFTER_SIGNUP", createdAt = now))
    }
}
