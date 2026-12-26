package backend.yappplus.gathering.application

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import java.time.Instant

data class GatheringCertificationPost(
    val id: Long,
    val authorName: String?,
    val createdAt: Instant,
)

data class AdminGatheringCertificationSnapshot(
    val summary: GatheringSummary,
    val leaderName: String?,
    val firstPostsByWeek: Map<GatheringWeek, GatheringCertificationPost>,
    val participationTarget: GatheringParticipationTarget? = null,
)

fun interface AdminGatheringCertificationPort {
    fun readCertification(gatheringId: Long, now: Instant): AdminGatheringCertificationSnapshot?
}

enum class GatheringCertificationStatus { COMPLETED, IN_PROGRESS, NOT_CERTIFIED }

data class AdminGatheringCertificationWeek(
    val week: Int,
    val startsAt: Instant,
    val endsAt: Instant,
    val status: GatheringCertificationStatus,
    val post: GatheringCertificationPost?,
)

data class AdminGatheringCertification(
    val gatheringId: Long,
    val title: String,
    val activityStartedAt: Instant,
    val activityEndsAt: Instant,
    val leaderName: String?,
    val participantCount: Int,
    val completedWeekCount: Int,
    val countedWeekCount: Int,
    val currentWeekStatus: GatheringCertificationStatus,
    val weeks: List<AdminGatheringCertificationWeek>,
    val participationTarget: GatheringParticipationTarget?,
)

class AdminGatheringCertificationQuery(private val port: AdminGatheringCertificationPort) {
    fun read(gatheringId: Long, now: Instant): AdminGatheringCertification {
        val snapshot = port.readCertification(gatheringId, now) ?: throw GatheringNotFoundException()
        val (gathering, participantCount, state) = snapshot.summary
        if (state != GatheringState.ACTIVE && state != GatheringState.ENDED) throw GatheringNotActiveException()

        val currentWeek = gathering.lastActivityWeekAt(now).number
        val weeks = (currentWeek downTo 1).map { number ->
            val week = GatheringWeek(number)
            val post = snapshot.firstPostsByWeek[week]
            val status = when {
                post != null -> GatheringCertificationStatus.COMPLETED
                number == currentWeek && state == GatheringState.ACTIVE -> GatheringCertificationStatus.IN_PROGRESS
                else -> GatheringCertificationStatus.NOT_CERTIFIED
            }
            val nextWeekStart = if (number < gathering.weekCount) gathering.activityWeekStartsAt(GatheringWeek(number + 1))
            else gathering.activityEndsAt
            val endsAt = gathering.activityEndedAt?.let { minOf(it, nextWeekStart) } ?: nextWeekStart
            AdminGatheringCertificationWeek(number, gathering.activityWeekStartsAt(week), endsAt, status, post)
        }
        val currentStatus = weeks.first().status
        return AdminGatheringCertification(
            gatheringId = gathering.id,
            title = gathering.definition.title,
            activityStartedAt = gathering.definition.recruitmentClosesAt,
            activityEndsAt = gathering.activityEndedAt?.let { minOf(it, gathering.activityEndsAt) } ?: gathering.activityEndsAt,
            leaderName = snapshot.leaderName,
            participantCount = participantCount,
            completedWeekCount = weeks.count { it.status == GatheringCertificationStatus.COMPLETED },
            countedWeekCount = weeks.count { it.status != GatheringCertificationStatus.IN_PROGRESS },
            currentWeekStatus = currentStatus,
            weeks = weeks,
            participationTarget = snapshot.participationTarget,
        )
    }
}

class GatheringNotActiveException : RuntimeException("Gathering activity is not active.")
