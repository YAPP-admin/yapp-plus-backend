package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Instant

data class GatheringRecruitmentPage(val items: List<GatheringSummary>, val nextAnchor: GatheringRecruitmentAnchor?)

class GatheringQueries(
    private val gatherings: GatheringQueryPort,
    private val approval: MemberApprovalAccessService,
) {
    fun appParticipants(requester: UserId, id: Long): GatheringParticipants {
        approval.requireApproved(requester)
        return adminParticipants(id)
    }

    fun adminParticipants(id: Long): GatheringParticipants =
        gatherings.findParticipants(id) ?: throw GatheringNotFoundException()

    fun appFind(requester: UserId, id: Long): GatheringSummary? {
        approval.requireApproved(requester)
        return gatherings.find(id)
    }

    fun appList(requester: UserId, afterId: Long?, limit: Int): List<GatheringSummary> {
        approval.requireApproved(requester)
        return gatherings.list(afterId, limit)
    }

    fun appRecruitmentPage(
        requester: UserId,
        asOf: Instant,
        after: GatheringRecruitmentAnchor?,
        onlyRecruitingOrActive: Boolean,
    ): GatheringRecruitmentPage {
        approval.requireApproved(requester)
        val rows = gatherings.listByRecruitment(asOf, after, PAGE_SIZE + 1, onlyRecruitingOrActive)
        val items = rows.take(PAGE_SIZE)
        val next = if (rows.size > PAGE_SIZE) items.last().gathering.let {
            GatheringRecruitmentAnchor(it.definition.recruitmentClosesAt, it.id)
        } else null
        return GatheringRecruitmentPage(items, next)
    }

    // The admin caller authenticates staff before invoking these queries.
    fun adminFind(id: Long): GatheringSummary? = gatherings.find(id)

    fun adminList(afterId: Long?, limit: Int): List<GatheringSummary> = gatherings.list(afterId, limit)

    private companion object {
        const val PAGE_SIZE = 20
    }
}
