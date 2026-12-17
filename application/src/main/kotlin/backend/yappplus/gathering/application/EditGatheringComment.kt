package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringCommentBody
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Instant

data class EditedGatheringComment(
    val id: Long,
    val body: String,
    val createdAt: Instant,
    val editedAt: Instant,
)

interface GatheringCommentEditPort {
    /** Changes only a visible comment owned by the requester while the gathering is active. */
    fun edit(
        requester: UserId,
        gatheringId: Long,
        postId: Long,
        commentId: Long,
        body: GatheringCommentBody,
    ): EditedGatheringComment
}

class EditGatheringComment(
    private val comments: GatheringCommentEditPort,
    private val approval: MemberApprovalAccessService,
) {
    fun edit(requester: UserId, gatheringId: Long, postId: Long, commentId: Long, body: String): EditedGatheringComment {
        approval.requireApproved(requester)
        return comments.edit(requester, gatheringId, postId, commentId, GatheringCommentBody(body))
    }
}

class GatheringCommentNotFoundException : RuntimeException("Gathering comment not found.")
class GatheringCommentAuthorRequiredException : RuntimeException("Only the comment author can edit it.")
class GatheringCommentEditClosedException : RuntimeException("The gathering is not open for comment edits.")
