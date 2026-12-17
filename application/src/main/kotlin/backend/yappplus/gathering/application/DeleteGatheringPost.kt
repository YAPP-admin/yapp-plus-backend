package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

fun interface DeleteGatheringPostPort {
    fun delete(gatheringId: Long, postId: Long, requester: UserId)
}

class DeleteGatheringPost(
    private val posts: DeleteGatheringPostPort,
    private val approval: MemberApprovalAccessService,
) {
    fun delete(requester: UserId, gatheringId: Long, postId: Long) {
        approval.requireApproved(requester)
        posts.delete(gatheringId, postId, requester)
    }
}

class GatheringPostDeleteForbiddenException : RuntimeException("Only a current participant can delete their own post.")
class GatheringPostDeleteClosedException : RuntimeException("The gathering is not active.")
