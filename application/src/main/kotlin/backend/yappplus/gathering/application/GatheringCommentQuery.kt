package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Instant

data class GatheringCommentAnchor(val createdAt: Instant, val id: Long)

data class GatheringComment(
    val anchor: GatheringCommentAnchor,
    val authorId: UserId,
    val authorName: String?,
    val authorWithdrawn: Boolean,
    val body: String,
)

data class GatheringCommentSnapshot(val activityOpen: Boolean, val comments: List<GatheringComment>)

interface GatheringCommentQueryPort {
    /** A null snapshot means the post is unavailable. An empty page still belongs to a visible post. */
    fun readComments(
        gatheringId: Long,
        postId: Long,
        now: Instant,
        after: GatheringCommentAnchor?,
        limit: Int,
    ): GatheringCommentSnapshot?
}

data class GatheringCommentItem(
    val comment: GatheringComment,
    val canEdit: Boolean,
    val canDelete: Boolean,
)

data class GatheringCommentPage(val items: List<GatheringCommentItem>, val nextAnchor: GatheringCommentAnchor?)

class GatheringCommentQuery(
    private val comments: GatheringCommentQueryPort,
    private val approval: MemberApprovalAccessService,
) {
    fun read(
        requester: UserId,
        gatheringId: Long,
        postId: Long,
        now: Instant,
        after: GatheringCommentAnchor?,
    ): GatheringCommentPage {
        approval.requireApproved(requester)
        val snapshot = comments.readComments(gatheringId, postId, now, after, PAGE_SIZE + 1)
            ?: throw GatheringPostCommentsNotFoundException()
        val items = snapshot.comments.take(PAGE_SIZE).map { comment ->
            val canManage = snapshot.activityOpen && comment.authorId == requester && !comment.authorWithdrawn
            GatheringCommentItem(comment, canEdit = canManage, canDelete = canManage)
        }
        val nextAnchor = if (snapshot.comments.size > PAGE_SIZE) items.last().comment.anchor else null
        return GatheringCommentPage(items, nextAnchor)
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}

class GatheringPostCommentsNotFoundException : RuntimeException("Gathering activity post not found.")
