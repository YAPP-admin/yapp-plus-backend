package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Instant

data class GatheringPostAnchor(val week: GatheringWeek, val createdAt: Instant, val id: Long)

data class GatheringActivityPost(
    val anchor: GatheringPostAnchor,
    val authorId: UserId,
    val authorName: String?,
    val body: String?,
    val photoPreviewReferences: List<String>,
    val photoCount: Int,
    val likeCount: Long,
    val commentCount: Long,
    val likedByMe: Boolean,
)

data class GatheringActivitySnapshot(
    val summary: GatheringSummary,
    val isParticipant: Boolean,
    val completedWeeks: Set<GatheringWeek>,
    val posts: List<GatheringActivityPost>,
)

data class GatheringActivityPostDetail(
    val post: GatheringActivityPost,
    val authorWithdrawn: Boolean,
    val photoReferences: List<String>,
)

val GATHERING_PHOTO_READ_TTL: java.time.Duration = java.time.Duration.ofMinutes(5)

fun interface GatheringPhotoReadPort {
    fun issueReadUrl(reference: String): String
}

interface GatheringActivityQueryPort {
    fun readPost(gatheringId: Long, postId: Long, requester: UserId, now: Instant): GatheringActivityPostDetail?

    /** Visibility, completion and the page rows come from the same storage snapshot. */
    fun readActivity(
        gatheringId: Long,
        requester: UserId,
        now: Instant,
        after: GatheringPostAnchor?,
        limit: Int,
    ): GatheringActivitySnapshot?
}

data class GatheringActivityWeek(val number: Int, val completed: Boolean)

data class GatheringActivityPostPreview(
    val post: GatheringActivityPost,
    val photoPreviewUrls: List<String>,
)

data class GatheringActivityPage(
    val weeks: List<GatheringActivityWeek>,
    val canWrite: Boolean,
    val items: List<GatheringActivityPostPreview>,
    val nextAnchor: GatheringPostAnchor?,
)

class GatheringActivityQuery(
    private val activities: GatheringActivityQueryPort,
    private val approval: MemberApprovalAccessService,
    private val photos: GatheringPhotoReadPort,
) {
    fun readPost(requester: UserId, gatheringId: Long, postId: Long, now: Instant): GatheringActivityPostView {
        approval.requireApproved(requester)
        val detail = activities.readPost(gatheringId, postId, requester, now)
            ?: throw GatheringActivityPostNotFoundException()
        return GatheringActivityPostView(
            detail.post, detail.authorWithdrawn, detail.photoReferences.map(photos::issueReadUrl), detail.photoReferences,
        )
    }

    fun read(requester: UserId, gatheringId: Long, now: Instant, after: GatheringPostAnchor?): GatheringActivityPage {
        approval.requireApproved(requester)
        val activity = activities.readActivity(gatheringId, requester, now, after, PAGE_SIZE + 1)
            ?: throw GatheringNotFoundException()
        val (gathering, _, state) = activity.summary
        if (state == GatheringState.SCHEDULED || state == GatheringState.RECRUITING || state == GatheringState.REJECTED) {
            throw GatheringActivityNotStartedException()
        }
        val weeks = (1..gathering.lastActivityWeekAt(now).number).map { number ->
            GatheringActivityWeek(number, GatheringWeek(number) in activity.completedWeeks)
        }
        val items = activity.posts.take(PAGE_SIZE)
        return GatheringActivityPage(
            weeks = weeks,
            canWrite = state == GatheringState.ACTIVE && activity.isParticipant,
            items = items.map { post ->
                GatheringActivityPostPreview(post, post.photoPreviewReferences.map(photos::issueReadUrl))
            },
            nextAnchor = if (activity.posts.size > PAGE_SIZE) items.last().anchor else null,
        )
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}

data class GatheringActivityPostView(
    val post: GatheringActivityPost,
    val authorWithdrawn: Boolean,
    val photoUrls: List<String>,
    val photoReferences: List<String>,
)

class GatheringActivityPostNotFoundException : RuntimeException("Gathering activity post not found.")
class GatheringPhotoUnavailableException(cause: Throwable? = null) : RuntimeException("Gathering photo storage is unavailable.", cause)

class GatheringActivityNotStartedException : RuntimeException("Gathering activity has not started.")
