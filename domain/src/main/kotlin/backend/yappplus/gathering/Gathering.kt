package backend.yappplus.gathering

import backend.yappplus.user.UserId
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class GatheringDefinition(
    val leaderId: UserId,
    val title: String,
    val subtitle: String,
    val thumbnailReference: String,
    val capacity: Int?,
    val recruitmentClosesAt: Instant,
    val endDate: LocalDate? = null,
    val openChatUrl: String? = null,
) {
    init {
        if (title.isBlank() || title.codePointCount(0, title.length) > 30 ||
            thumbnailReference.isBlank() || (capacity != null && (capacity < 2 || subtitle.isBlank())) ||
            (endDate != null && endDate < recruitmentClosesAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate())
        ) {
            throw InvalidGatheringDefinitionException()
        }
    }

    fun requireClosingAfterCreation(createdAt: Instant) {
        if (recruitmentClosesAt <= createdAt) throw InvalidGatheringDefinitionException()
    }
}

enum class GatheringState { SCHEDULED, RECRUITING, REJECTED, ACTIVE, ENDED }

data class Gathering(
    val id: Long,
    val definition: GatheringDefinition,
    val createdAt: Instant,
    val activityEndedAt: Instant? = null,
) {
    private val activityPeriod = GatheringActivityPeriod(definition.recruitmentClosesAt.atZone(KOREA).toLocalDate(), definition.endDate)

    val weekCount get() = activityPeriod.weekCount

    val activityEndsAt: Instant
        get() = activityPeriod.endsOn.plusDays(1).atStartOfDay(KOREA).toInstant()

    fun activityWeekStartsAt(week: GatheringWeek): Instant =
        if (week.number == 1) definition.recruitmentClosesAt
        else activityPeriod.weekStartsOn(week).atStartOfDay(KOREA).toInstant()

    fun stateAt(now: Instant, hasMemberAtClose: Boolean): GatheringState {
        val closesAt = definition.recruitmentClosesAt
        if (now < closesAt) return if (definition.capacity == null) GatheringState.SCHEDULED else GatheringState.RECRUITING
        if (definition.capacity != null && !hasMemberAtClose) return GatheringState.REJECTED

        val endsAt = activityEndedAt?.let { minOf(it, activityEndsAt) } ?: activityEndsAt
        return if (now < endsAt) GatheringState.ACTIVE else GatheringState.ENDED
    }

    /** The caller has established that activity started. The end instant is exclusive. */
    fun lastActivityWeekAt(now: Instant): GatheringWeek {
        val lastActiveInstant = activityEndedAt?.let { minOf(now, it.minusNanos(1)) } ?: now
        val date = minOf(lastActiveInstant.atZone(KOREA).toLocalDate(), activityPeriod.endsOn)
        return checkNotNull(activityPeriod.weekOn(date))
    }

    companion object {
        private val KOREA: ZoneId = ZoneId.of("Asia/Seoul")

        /** Inclusive deadline bound for a gathering with a member at close to remain active. */
        fun earliestActiveRecruitmentClosingAt(now: Instant): Instant =
            GatheringActivityPeriod.earliestClosingDateStillActiveOn(now.atZone(KOREA).toLocalDate())
                .atStartOfDay(KOREA).toInstant()
    }
}

class InvalidGatheringDefinitionException : RuntimeException("Invalid gathering definition.")
