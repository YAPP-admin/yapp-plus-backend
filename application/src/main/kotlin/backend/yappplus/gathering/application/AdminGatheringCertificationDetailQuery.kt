package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import java.time.Instant

interface AdminGatheringCertificationDetailPort {
    fun read(gatheringId: Long, week: GatheringWeek, now: Instant): AdminGatheringCertificationDetailSnapshot?
}

data class AdminGatheringCertificationDetailSnapshot(
    val summary: GatheringSummary,
    val post: AdminGatheringCertificationPost?,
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
        val (summary, post) = details.read(gatheringId, week, now) ?: throw GatheringNotFoundException()
        if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) throw AdminGatheringCertificationNotActiveException()

        val gathering = summary.gathering
        val currentWeek = gathering.lastActivityWeekAt(now)
        if (week.number > currentWeek.number) throw AdminGatheringCertificationFutureWeekException()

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
            representativePost = post?.let { AdminGatheringCertificationPostView(it, it.photoReferences.map(photos::issueReadUrl)) },
        )
    }
}

class AdminGatheringCertificationNotActiveException : RuntimeException("Gathering is not active.")
class AdminGatheringCertificationFutureWeekException : RuntimeException("Gathering week has not started.")
