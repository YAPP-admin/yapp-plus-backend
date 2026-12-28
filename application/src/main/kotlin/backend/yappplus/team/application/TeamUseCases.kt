package backend.yappplus.team.application

import backend.yappplus.gathering.application.GatheringMemberCategory
import backend.yappplus.user.Position

data class TeamMemberCommand(
    val membershipId: Long,
    val expectedCurrentTeamId: Long?,
)

data class CreateTeamCommand(
    val generationId: Long,
    val name: String,
    val serviceName: String?,
    val members: List<TeamMemberCommand>,
    val actorStaffId: Long,
)

data class UpdateTeamCommand(
    val generationId: Long,
    val teamId: Long,
    val expectedVersion: Long,
    val name: String,
    val serviceName: String?,
    val actorStaffId: Long,
)

data class ReplaceTeamMembersCommand(
    val generationId: Long,
    val teamId: Long,
    val expectedVersion: Long,
    val members: List<TeamMemberCommand>,
    val actorStaffId: Long,
)

data class TeamMemberView(
    val membershipId: Long,
    val name: String,
    val position: Position?,
)

data class TeamView(
    val teamId: Long,
    val name: String,
    val serviceName: String?,
    val totalMemberCount: Int,
    val version: Long,
    val members: List<TeamMemberView>,
)

data class TeamMemberCandidateView(
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val assigned: Boolean,
    val currentTeam: CurrentTeamView?,
    val userId: Long,
    val memberCategory: GatheringMemberCategory?,
)

data class CurrentTeamView(val teamId: Long, val name: String)

interface TeamManagementPort {
    fun create(command: CreateTeamCommand): TeamView
    fun findAll(generationId: Long): List<TeamView>
    fun find(generationId: Long, teamId: Long): TeamView
    fun update(command: UpdateTeamCommand): TeamView
    fun delete(generationId: Long, teamId: Long, actorStaffId: Long)
    fun findCandidates(generationId: Long, assigned: Boolean?): List<TeamMemberCandidateView>
    fun replaceMembers(command: ReplaceTeamMembersCommand): TeamView
}

class TeamManagementService(private val port: TeamManagementPort) {
    fun create(command: CreateTeamCommand): TeamView {
        validateGenerationAndActor(command.generationId, command.actorStaffId)
        validateMembers(command.members, requireAtLeastOne = true)
        return port.create(command.copy(name = command.name.trim()))
    }

    fun findAll(generationId: Long): List<TeamView> {
        require(generationId > 0) { "generationId must be positive." }
        return port.findAll(generationId)
    }

    fun find(generationId: Long, teamId: Long): TeamView {
        require(generationId > 0 && teamId > 0) { "generationId and teamId must be positive." }
        return port.find(generationId, teamId)
    }

    fun update(command: UpdateTeamCommand): TeamView {
        validateGenerationAndActor(command.generationId, command.actorStaffId)
        require(command.teamId > 0 && command.expectedVersion >= 0) { "Invalid team update identifiers." }
        require(command.name.isNotBlank()) { "Team name must not be blank." }
        return port.update(command.copy(name = command.name.trim()))
    }

    fun delete(generationId: Long, teamId: Long, actorStaffId: Long) {
        validateGenerationAndActor(generationId, actorStaffId)
        require(teamId > 0) { "teamId must be positive." }
        port.delete(generationId, teamId, actorStaffId)
    }

    fun findCandidates(generationId: Long, assigned: Boolean?): List<TeamMemberCandidateView> {
        require(generationId > 0) { "generationId must be positive." }
        return port.findCandidates(generationId, assigned)
    }

    fun replaceMembers(command: ReplaceTeamMembersCommand): TeamView {
        validateGenerationAndActor(command.generationId, command.actorStaffId)
        require(command.teamId > 0 && command.expectedVersion >= 0) { "Invalid team member replacement identifiers." }
        validateMembers(command.members, requireAtLeastOne = false)
        return port.replaceMembers(command)
    }

    private fun validateMembers(members: List<TeamMemberCommand>, requireAtLeastOne: Boolean) {
        require(!requireAtLeastOne || members.isNotEmpty()) { "At least one team member is required when creating a team." }
        require(members.map { it.membershipId }.distinct().size == members.size) {
            "Duplicate membership ids are not allowed."
        }
        require(members.all { it.membershipId > 0 && (it.expectedCurrentTeamId == null || it.expectedCurrentTeamId > 0) }) {
            "Membership identifiers must be positive."
        }
    }

    private fun validateGenerationAndActor(generationId: Long, actorStaffId: Long) {
        require(generationId > 0 && actorStaffId > 0) { "generationId and actorStaffId must be positive." }
    }
}

open class TeamNotFoundException(message: String) : RuntimeException(message)
class GenerationNotFoundForTeamException(generationId: Long) : TeamNotFoundException("Generation was not found: $generationId")
class TeamMemberNotFoundException(membershipId: Long) : TeamNotFoundException("Membership was not found: $membershipId")
class TeamNameConflictException(message: String) : RuntimeException(message)
class TeamMemberIneligibleException(message: String) : RuntimeException(message)
class TeamVersionConflictException(message: String) : RuntimeException(message)
class TeamAssignmentStaleException(message: String) : RuntimeException(message)
