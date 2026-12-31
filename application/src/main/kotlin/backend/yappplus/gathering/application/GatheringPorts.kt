package backend.yappplus.gathering.application

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringState
import backend.yappplus.user.UserId
import backend.yappplus.user.Position
import backend.yappplus.user.MembershipStatus
import java.time.Instant

data class GatheringSummary(
    val gathering: Gathering,
    val participantCount: Int,
    val state: GatheringState,
)

data class GatheringRecruitmentAnchor(val closesAt: Instant, val id: Long)

enum class GatheringParticipantRole { LEADER, MEMBER }

data class GatheringParticipant(
    val name: String,
    val role: GatheringParticipantRole,
    val generationNumber: Int?,
    val position: Position?,
    val userId: Long,
    val generationId: Long?,
    val membershipStatus: MembershipStatus?,
)

data class GatheringParticipants(
    val title: String,
    val subtitle: String,
    val thumbnailReference: String,
    val capacity: Int?,
    val participants: List<GatheringParticipant>,
    val openChatUrl: String? = null,
)

interface GatheringQueryPort {
    fun find(id: Long): GatheringSummary?

    fun findParticipants(id: Long): GatheringParticipants?

    /** Visible gatherings in ascending ID order, starting after the given ID. */
    fun list(afterId: Long?, limit: Int): List<GatheringSummary>

    fun listByDate(asOf: Instant, after: GatheringDateKey?, limit: Int): List<GatheringSummary>

    /** Open recruitment first, then deadline and ID ascending, at the page's original evaluation time. */
    fun listByRecruitment(
        asOf: Instant,
        after: GatheringRecruitmentAnchor?,
        limit: Int,
        onlyRecruitingOrActive: Boolean = false,
    ): List<GatheringSummary>
}

/** Storage operations for authenticated admin use cases. */
interface GatheringCommandPort {
    fun create(
        definition: GatheringDefinition,
        targetGenerationIds: Set<Long> = emptySet(),
        targetMemberCategories: Set<GatheringMemberCategory> = emptySet(),
        initialMembers: Set<UserId> = emptySet(),
    ): Gathering

    /** An existing member's addition is idempotent. The leader already participates. */
    fun addMember(gatheringId: Long, userId: UserId)
    fun removeMember(gatheringId: Long, userId: UserId)
    fun update(gatheringId: Long, definition: GatheringDefinition, members: Set<UserId>)
    fun end(gatheringId: Long)
    fun delete(gatheringId: Long)
}

class GatheringDeletionConflictException : RuntimeException("Gathering has certification history.")

class GatheringNotFoundException : RuntimeException("Gathering not found.")
class GatheringMembershipClosedException : RuntimeException("Gathering membership is closed.")
class GatheringCapacityReachedException : RuntimeException("Gathering capacity is reached.")
class GatheringPersistenceException(cause: Throwable) : RuntimeException("Gathering persistence failed.", cause)
