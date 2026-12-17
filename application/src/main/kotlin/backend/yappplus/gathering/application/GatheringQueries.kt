package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

class GatheringQueries(
    private val gatherings: GatheringQueryPort,
    private val approval: MemberApprovalAccessService,
) {
    fun appFind(requester: UserId, id: Long): GatheringSummary? {
        approval.requireApproved(requester)
        return gatherings.find(id)
    }

    fun appList(requester: UserId, afterId: Long?, limit: Int): List<GatheringSummary> {
        approval.requireApproved(requester)
        return gatherings.list(afterId, limit)
    }

    // The admin caller authenticates staff before invoking these queries.
    fun adminFind(id: Long): GatheringSummary? = gatherings.find(id)

    fun adminList(afterId: Long?, limit: Int): List<GatheringSummary> = gatherings.list(afterId, limit)
}
