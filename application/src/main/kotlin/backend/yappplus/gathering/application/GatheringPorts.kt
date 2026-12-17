package backend.yappplus.gathering.application

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringState
import backend.yappplus.user.UserId

data class GatheringSummary(
    val gathering: Gathering,
    val participantCount: Int,
    val state: GatheringState,
)

interface GatheringQueryPort {
    fun find(id: Long): GatheringSummary?

    /** Visible gatherings in ascending ID order, starting after the given ID. */
    fun list(afterId: Long?, limit: Int): List<GatheringSummary>
}

/** Storage operations for authenticated admin use cases. */
interface GatheringCommandPort {
    fun create(definition: GatheringDefinition): Gathering

    /** An existing member's addition is idempotent. The leader already participates. */
    fun addMember(gatheringId: Long, userId: UserId)
}

class GatheringNotFoundException : RuntimeException("Gathering not found.")
class GatheringMembershipClosedException : RuntimeException("Gathering membership is closed.")
class GatheringCapacityReachedException : RuntimeException("Gathering capacity is reached.")
class GatheringPersistenceException(cause: Throwable) : RuntimeException("Gathering persistence failed.", cause)
