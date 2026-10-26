package backend.yappplus.team.persistence

import backend.yappplus.team.application.CreateTeamCommand
import backend.yappplus.team.application.CurrentTeamView
import backend.yappplus.team.application.GenerationNotFoundForTeamException
import backend.yappplus.team.application.ReplaceTeamMembersCommand
import backend.yappplus.team.application.TeamAssignmentStaleException
import backend.yappplus.team.application.TeamManagementPort
import backend.yappplus.team.application.TeamMemberCandidateView
import backend.yappplus.team.application.TeamMemberCommand
import backend.yappplus.team.application.TeamMemberIneligibleException
import backend.yappplus.team.application.TeamMemberNotFoundException
import backend.yappplus.team.application.TeamMemberView
import backend.yappplus.team.application.TeamNameConflictException
import backend.yappplus.team.application.TeamNotFoundException
import backend.yappplus.team.application.TeamVersionConflictException
import backend.yappplus.team.application.TeamView
import backend.yappplus.team.application.UpdateTeamCommand
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.persistence.GenerationJpaRepository
import backend.yappplus.user.persistence.MembershipJpaEntity
import backend.yappplus.user.persistence.TeamJpaEntity
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import jakarta.persistence.LockModeType
import java.time.Instant

internal interface TeamJpaRepository : JpaRepository<TeamJpaEntity, Long> {
    fun findByGenerationIdAndDeletedAtIsNullOrderByIdAsc(generationId: Long): List<TeamJpaEntity>

    fun findByIdAndGenerationIdAndDeletedAtIsNull(id: Long, generationId: Long): TeamJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select team from TeamJpaEntity team where team.id = :id and team.generationId = :generationId")
    fun findForUpdate(@Param("id") id: Long, @Param("generationId") generationId: Long): TeamJpaEntity?
}

internal interface TeamMembershipJpaRepository : JpaRepository<MembershipJpaEntity, Long> {
    @Query("select membership from MembershipJpaEntity membership where membership.generation.id = :generationId and membership.status = :status order by membership.id asc")
    fun findCandidates(@Param("generationId") generationId: Long, @Param("status") status: MembershipStatus): List<MembershipJpaEntity>

    @Query("select membership from MembershipJpaEntity membership where membership.generation.id = :generationId and membership.team.id = :teamId order by membership.id asc")
    fun findByTeam(@Param("generationId") generationId: Long, @Param("teamId") teamId: Long): List<MembershipJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select membership from MembershipJpaEntity membership where membership.generation.id = :generationId and membership.id in :ids order by membership.id asc")
    fun findForUpdate(@Param("generationId") generationId: Long, @Param("ids") ids: Collection<Long>): List<MembershipJpaEntity>
}

@Repository
internal class TeamPersistenceAdapter(
    private val teamRepository: TeamJpaRepository,
    private val membershipRepository: TeamMembershipJpaRepository,
    private val generationRepository: GenerationJpaRepository,
) : TeamManagementPort {
    @Transactional
    override fun create(command: CreateTeamCommand): TeamView {
        requireGeneration(command.generationId)
        val memberships = lockAndValidateMembers(command.generationId, command.members)
        val now = Instant.now()
        val team = try {
            teamRepository.saveAndFlush(
                TeamJpaEntity(
                    generationId = command.generationId,
                    name = command.name,
                    serviceName = command.serviceName,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } catch (exception: DataIntegrityViolationException) {
            throw TeamNameConflictException("An active team with the same name already exists in this generation.")
        }
        ensureExpectedAssignments(memberships, command.members)
        memberships.forEach { it.team = team }
        writeLog("team.created", command.actorStaffId, command.generationId, requireNotNull(team.id), memberships.map { requireNotNull(it.id) })
        return team.toView(memberships)
    }

    @Transactional(readOnly = true)
    override fun findAll(generationId: Long): List<TeamView> {
        requireGeneration(generationId)
        return teamRepository.findByGenerationIdAndDeletedAtIsNullOrderByIdAsc(generationId).map { team ->
            team.toView(membershipRepository.findByTeam(generationId, requireNotNull(team.id)))
        }
    }

    @Transactional(readOnly = true)
    override fun find(generationId: Long, teamId: Long): TeamView {
        requireGeneration(generationId)
        val team = teamRepository.findByIdAndGenerationIdAndDeletedAtIsNull(teamId, generationId)
            ?: throw TeamNotFoundException("Team was not found: $teamId")
        return team.toView(membershipRepository.findByTeam(generationId, teamId))
    }

    @Transactional
    override fun update(command: UpdateTeamCommand): TeamView {
        requireGeneration(command.generationId)
        val team = teamRepository.findForUpdate(command.teamId, command.generationId)
            ?.takeIf { it.deletedAt == null }
            ?: throw TeamNotFoundException("Team was not found: ${command.teamId}")
        if (team.version != command.expectedVersion) throw TeamVersionConflictException("Team version is stale.")
        team.name = command.name
        team.serviceName = command.serviceName
        team.updatedAt = Instant.now()
        try {
            teamRepository.flush()
        } catch (exception: DataIntegrityViolationException) {
            throw TeamNameConflictException("An active team with the same name already exists in this generation.")
        }
        val members = membershipRepository.findByTeam(command.generationId, command.teamId)
        writeLog("team.metadata_updated", command.actorStaffId, command.generationId, command.teamId, members.map { requireNotNull(it.id) })
        return team.toView(members)
    }

    @Transactional
    override fun delete(generationId: Long, teamId: Long, actorStaffId: Long) {
        requireGeneration(generationId)
        val team = teamRepository.findForUpdate(teamId, generationId)
            ?.takeIf { it.deletedAt == null }
            ?: throw TeamNotFoundException("Team was not found: $teamId")
        val members = membershipRepository.findByTeam(generationId, teamId)
        members.forEach { it.team = null }
        team.deletedAt = Instant.now()
        team.updatedAt = Instant.now()
        writeLog("team.deleted", actorStaffId, generationId, teamId, members.map { requireNotNull(it.id) })
    }

    @Transactional(readOnly = true)
    override fun findCandidates(generationId: Long, assigned: Boolean?): List<TeamMemberCandidateView> {
        requireGeneration(generationId)
        return membershipRepository.findCandidates(generationId, MembershipStatus.PLAYER)
            .map { membership ->
                val team = membership.team?.takeIf { it.deletedAt == null }
                TeamMemberCandidateView(
                    membershipId = requireNotNull(membership.id),
                    name = membership.user.name ?: "탈퇴 사용자",
                    position = membership.position,
                    assigned = team != null,
                    currentTeam = team?.let { CurrentTeamView(requireNotNull(it.id), it.name) },
                )
            }
            .filter { assigned == null || it.assigned == assigned }
    }

    @Transactional
    override fun replaceMembers(command: ReplaceTeamMembersCommand): TeamView {
        requireGeneration(command.generationId)
        val team = teamRepository.findForUpdate(command.teamId, command.generationId)
            ?.takeIf { it.deletedAt == null }
            ?: throw TeamNotFoundException("Team was not found: ${command.teamId}")
        if (team.version != command.expectedVersion) throw TeamVersionConflictException("Team version is stale.")
        val current = membershipRepository.findByTeam(command.generationId, command.teamId)
        val ids = (current.mapNotNull { it.id } + command.members.map { it.membershipId }).distinct().sorted()
        val locked = if (ids.isEmpty()) emptyList() else membershipRepository.findForUpdate(command.generationId, ids)
        if (locked.size != ids.size) throw TeamMemberNotFoundException(ids.first { id -> locked.none { it.id == id } })
        validateMemberships(command.generationId, locked)
        ensureExpectedAssignments(locked, command.members)
        locked.filter { it.team?.id == team.id }.forEach { it.team = null }
        val byId = locked.associateBy { requireNotNull(it.id) }
        command.members.forEach { byId.getValue(it.membershipId).team = team }
        team.updatedAt = Instant.now()
        teamRepository.flush()
        writeLog("team.members_replaced", command.actorStaffId, command.generationId, command.teamId, command.members.map { it.membershipId })
        return team.toView(membershipRepository.findByTeam(command.generationId, command.teamId))
    }

    private fun requireGeneration(generationId: Long) {
        if (!generationRepository.existsById(generationId)) throw GenerationNotFoundForTeamException(generationId)
    }

    private fun lockAndValidateMembers(generationId: Long, commands: List<TeamMemberCommand>): List<MembershipJpaEntity> {
        val ids = commands.map { it.membershipId }.sorted()
        val memberships = membershipRepository.findForUpdate(generationId, ids)
        if (memberships.size != ids.size) throw TeamMemberNotFoundException(ids.first { id -> memberships.none { it.id == id } })
        validateMemberships(generationId, memberships)
        return memberships
    }

    private fun validateMemberships(generationId: Long, memberships: List<MembershipJpaEntity>) {
        memberships.forEach {
            if (it.generation.id != generationId || it.status != MembershipStatus.PLAYER) {
                throw TeamMemberIneligibleException("Only PLAYER Memberships in the target generation can belong to a team.")
            }
        }
    }

    private fun ensureExpectedAssignments(memberships: List<MembershipJpaEntity>, commands: List<TeamMemberCommand>) {
        val expected = commands.associateBy { it.membershipId }
        memberships.filter { expected.containsKey(it.id) }.forEach { membership ->
            val command = expected.getValue(requireNotNull(membership.id))
            val actual = membership.team?.takeIf { it.deletedAt == null }?.id
            if (actual != command.expectedCurrentTeamId) {
                throw TeamAssignmentStaleException("Membership ${membership.id} team assignment is stale.")
            }
        }
    }

    private fun writeLog(event: String, actorStaffId: Long, generationId: Long, teamId: Long, membershipIds: List<Long>) {
        logger.info("event={} actorStaffId={} generationId={} teamId={} membershipIds={}", event, actorStaffId, generationId, teamId, membershipIds.sorted())
    }

    companion object {
        private val logger = org.slf4j.LoggerFactory.getLogger(TeamPersistenceAdapter::class.java)
    }
}

private fun TeamJpaEntity.toView(memberships: List<MembershipJpaEntity>): TeamView = TeamView(
    teamId = requireNotNull(id),
    name = name,
    serviceName = serviceName,
    totalMemberCount = memberships.size,
    version = version,
    members = memberships.sortedBy { it.id }.map {
        TeamMemberView(requireNotNull(it.id), it.user.name ?: "탈퇴 사용자", it.position)
    },
)
