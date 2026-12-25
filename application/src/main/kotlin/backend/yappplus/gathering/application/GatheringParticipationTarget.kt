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
    ): Gathering {
        val generations = generationIds.toSet()
        val categories = memberCategories.toSet()
        if (generations.isEmpty() || generationIds.size != generations.size || generations.any { it <= 0 } ||
            categories.isEmpty() || memberCategories.size != categories.size
        ) {
            throw InvalidGatheringTargetException()
        }
        return port.create(definition, generations, categories)
    }

    fun end(gatheringId: Long) = port.end(gatheringId)

    fun delete(gatheringId: Long) = port.delete(gatheringId)

    fun addMember(gatheringId: Long, userId: UserId) {
        port.addMember(gatheringId, userId)
    }
}
