package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringCommentBody
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

data class CreatedGatheringComment(val comment: GatheringComment, val commentCount: Long)

interface GatheringCommentCreatePort {
    fun createComment(requester: UserId, gatheringId: Long, postId: Long, body: GatheringCommentBody): CreatedGatheringComment
}

class CreateGatheringComment(
    private val comments: GatheringCommentCreatePort,
    private val approval: MemberApprovalAccessService,
) {
    fun create(requester: UserId, gatheringId: Long, postId: Long, body: String): CreatedGatheringComment {
        approval.requireApproved(requester)
        return comments.createComment(requester, gatheringId, postId, GatheringCommentBody(body))
    }
}

class GatheringCommentCreateClosedException : RuntimeException("The gathering is not open for new comments.")
