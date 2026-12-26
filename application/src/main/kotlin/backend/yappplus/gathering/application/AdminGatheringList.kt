package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringState
import java.time.Instant

enum class AdminGatheringTab { OPERATING, ENDED }

data class AdminGatheringListEntry(
    val id: Long,
    val title: String,
    val leaderName: String?,
    val participantCount: Int,
    val capacity: Int?,
    val state: GatheringState,
    val createdAt: Instant,
    val recruitmentClosesAt: Instant,
    val participationTarget: GatheringParticipationTarget? = null,
    val currentWeekStatus: GatheringCertificationStatus? = null,
    val openingGenerationId: Long? = null,
    val startDate: java.time.LocalDate? = null,
    val endDate: java.time.LocalDate? = null,
    val description: String? = null,
    val openChatUrl: String? = null,
    val thumbnailReference: String? = null,
) {
    fun anchor() = AdminGatheringAnchor(state == GatheringState.ACTIVE, createdAt, id)
}

data class AdminGatheringAnchor(val active: Boolean, val createdAt: Instant, val id: Long)

data class AdminGatheringListCriteria(
    val generationId: Long,
    val tab: AdminGatheringTab,
    val query: String,
    val asOf: Instant,
    val after: AdminGatheringAnchor?,
)

data class AdminGatheringListResult(
    val items: List<AdminGatheringListEntry>,
    val operatingCount: Long,
    val endedCount: Long,
)

fun interface AdminGatheringListPort {
    fun list(criteria: AdminGatheringListCriteria, limit: Int): AdminGatheringListResult
}

data class AdminGatheringPage(
    val items: List<AdminGatheringListEntry>,
    val operatingCount: Long,
    val endedCount: Long,
    val nextAnchor: AdminGatheringAnchor?,
)

class AdminGatheringList(private val gatherings: AdminGatheringListPort) {
    fun list(criteria: AdminGatheringListCriteria): AdminGatheringPage {
        val result = gatherings.list(criteria, PAGE_SIZE + 1)
        val items = result.items.take(PAGE_SIZE)
        val nextAnchor = if (result.items.size > PAGE_SIZE) items.last().anchor() else null
        return AdminGatheringPage(items, result.operatingCount, result.endedCount, nextAnchor)
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
