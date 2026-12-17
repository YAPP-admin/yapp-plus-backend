package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

interface GatheringCommentDeletePort {
    /** Logically deletes an owned comment in an active gathering. Repeated deletion preserves the original timestamp. */
    fun delete(requester: UserId, gatheringId: Long, postId: Long, commentId: Long)
}

class DeleteGatheringComment(
    private val comments: GatheringCommentDeletePort,
    private val approval: MemberApprovalAccessService,
) {
    fun delete(requester: UserId, gatheringId: Long, postId: Long, commentId: Long) {
        approval.requireApproved(requester)
        comments.delete(requester, gatheringId, postId, commentId)
    }
}

class GatheringCommentDeleteTargetNotFoundException : RuntimeException("Gathering comment not found.")
class GatheringCommentDeleteForbiddenException : RuntimeException("Only the comment author can delete it.")
class GatheringCommentDeleteClosedException : RuntimeException("The gathering is not open for comment deletion.")
