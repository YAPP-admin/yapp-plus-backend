package backend.yappplus.gathering.application

import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService

data class GatheringPostLikeState(val likedByMe: Boolean, val likeCount: Long)

interface GatheringPostLikePort {
    fun setLike(gatheringId: Long, postId: Long, requester: UserId, liked: Boolean): GatheringPostLikeState
}

class GatheringPostLikes(
    private val likes: GatheringPostLikePort,
    private val approval: MemberApprovalAccessService,
) {
    fun setLike(requester: UserId, gatheringId: Long, postId: Long, liked: Boolean): GatheringPostLikeState {
        approval.requireApproved(requester)
        return likes.setLike(gatheringId, postId, requester, liked)
    }
}

class GatheringPostLikesClosedException : RuntimeException("The gathering is not active.")
