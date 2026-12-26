package backend.yappplus.gathering.application

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.user.UserId

enum class GatheringMemberCategory { PLAYER, ACTIVE_STAFF, FORMER_STAFF, OB, COMPLETED_MEMBER }

data class GatheringTargetGeneration(val generationId: Long, val generationNumber: Int)

data class GatheringParticipationTarget(
    val generations: List<GatheringTargetGeneration>,
    val memberCategories: List<GatheringMemberCategory>,
)

class InvalidGatheringTargetException : RuntimeException("Invalid gathering participation target.")
class GatheringParticipantIneligibleException : RuntimeException("The selected user is not eligible to participate.")

class AdminGatheringCommands(private val port: GatheringCommandPort) {
    fun create(
        definition: GatheringDefinition,
        generationIds: List<Long>,
        memberCategories: List<GatheringMemberCategory>,
        initialMembers: List<UserId>,
    ): Gathering {
        val generations = generationIds.toSet()
        val categories = memberCategories.toSet()
        if (generations.isEmpty() || generationIds.size != generations.size || generations.any { it <= 0 } ||
            categories.isEmpty() || memberCategories.size != categories.size
        ) {
            throw InvalidGatheringTargetException()
        }
        validateRoster(definition, initialMembers)
        return port.create(definition, generations, categories, initialMembers.toSet())
    }

    private fun validateRoster(definition: GatheringDefinition, initialMembers: List<UserId>) {
        if (initialMembers.isEmpty() || initialMembers.distinct().size != initialMembers.size ||
            definition.leaderId in initialMembers
        ) throw InvalidGatheringTargetException()
    }

    fun update(gatheringId: Long, definition: GatheringDefinition, members: List<UserId>) {
        validateRoster(definition, members)
        port.update(gatheringId, definition, members.toSet())
    }

    fun removeMember(gatheringId: Long, userId: UserId) = port.removeMember(gatheringId, userId)
    fun end(gatheringId: Long) = port.end(gatheringId)

    fun delete(gatheringId: Long) = port.delete(gatheringId)

    fun addMember(gatheringId: Long, userId: UserId) {
        port.addMember(gatheringId, userId)
    }
}
