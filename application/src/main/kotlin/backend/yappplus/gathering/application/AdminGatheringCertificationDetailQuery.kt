package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import java.time.Instant

interface AdminGatheringCertificationDetailPort {
    fun read(
        gatheringId: Long, week: GatheringWeek, now: Instant, after: GatheringPostAnchor? = null, limit: Int = 1,
    ): AdminGatheringCertificationDetailSnapshot?
}

data class AdminGatheringCertificationDetailSnapshot(
    val summary: GatheringSummary,
    val posts: List<AdminGatheringCertificationPost>,
)

data class AdminGatheringCertificationPost(
    val id: Long,
    val authorName: String?,
    val createdAt: Instant,
    val body: String?,
    val photoReferences: List<String>,
    val likeCount: Long,
    val commentCount: Long,
    val comments: List<AdminGatheringCertificationComment>,
) {
    companion object {
        const val COMMENT_LIMIT = 20
    }
}

data class AdminGatheringCertificationComment(val id: Long, val authorName: String?, val body: String)

enum class AdminGatheringCertificationDetailStatus { COMPLETED, IN_PROGRESS, NOT_CERTIFIED }

data class AdminGatheringCertificationDetail(
    val gatheringId: Long,
    val title: String,
    val weekNumber: Int,
    val startsAt: Instant,
    val endsAt: Instant,
    val status: AdminGatheringCertificationDetailStatus,
    val representativePost: AdminGatheringCertificationPostView?,
)

data class AdminGatheringCertificationPostView(
    val post: AdminGatheringCertificationPost,
    val photoUrls: List<String>,
)

class AdminGatheringCertificationDetailQuery(
    private val details: AdminGatheringCertificationDetailPort,
    private val photos: GatheringPhotoReadPort,
) {
    fun read(gatheringId: Long, week: GatheringWeek, now: Instant): AdminGatheringCertificationDetail {
        val snapshot = snapshot(gatheringId, week, now, null, 1)
        val summary = snapshot.summary
        val post = snapshot.posts.firstOrNull()
        val gathering = summary.gathering
        val currentWeek = gathering.lastActivityWeekAt(now)

        val nextWeekStart = if (week.number == GatheringWeek.COUNT) {
            gathering.activityEndsAt
        } else {
            gathering.activityWeekStartsAt(GatheringWeek(week.number + 1))
        }
        val endsAt = gathering.activityEndedAt?.let { minOf(it, nextWeekStart) } ?: nextWeekStart
        return AdminGatheringCertificationDetail(
            gatheringId = gathering.id,
            title = gathering.definition.title,
            weekNumber = week.number,
            startsAt = gathering.activityWeekStartsAt(week),
            endsAt = endsAt,
            status = when {
                post != null -> AdminGatheringCertificationDetailStatus.COMPLETED
                week == currentWeek && summary.state == GatheringState.ACTIVE -> AdminGatheringCertificationDetailStatus.IN_PROGRESS
                else -> AdminGatheringCertificationDetailStatus.NOT_CERTIFIED
            },
            representativePost = post?.let(::view),
        )
    }

    fun posts(gatheringId: Long, week: GatheringWeek, now: Instant, after: GatheringPostAnchor?): AdminGatheringWeekPosts {
        val pageSize = 20
        val rows = snapshot(gatheringId, week, now, after, pageSize + 1).posts
        val items = rows.take(pageSize)
        val next = if (rows.size > pageSize) items.last().let { GatheringPostAnchor(week, it.createdAt, it.id) } else null
        return AdminGatheringWeekPosts(items.map(::view), next)
    }

    private fun snapshot(
        gatheringId: Long, week: GatheringWeek, now: Instant, after: GatheringPostAnchor?, limit: Int,
    ): AdminGatheringCertificationDetailSnapshot {
        val snapshot = details.read(gatheringId, week, now, after, limit) ?: throw GatheringNotFoundException()
        val summary = snapshot.summary
        if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) throw AdminGatheringCertificationNotActiveException()

        val gathering = summary.gathering
        val currentWeek = gathering.lastActivityWeekAt(now)
        if (week.number > currentWeek.number) throw AdminGatheringCertificationFutureWeekException()

        return snapshot
    }

    private fun view(post: AdminGatheringCertificationPost) =
        AdminGatheringCertificationPostView(post, post.photoReferences.map(photos::issueReadUrl))
}

data class AdminGatheringWeekPosts(
    val items: List<AdminGatheringCertificationPostView>,
    val nextAnchor: GatheringPostAnchor?,
)

class AdminGatheringCertificationNotActiveException : RuntimeException("Gathering is not active.")
class AdminGatheringCertificationFutureWeekException : RuntimeException("Gathering week has not started.")
