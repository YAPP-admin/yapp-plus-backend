package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.math.BigDecimal

enum class CurrentWeekAttendanceStatus {
    NOT_ELIGIBLE,
    NOT_OPEN,
    AVAILABLE,
}

data class CurrentWeekSessionView(
    val weekStartDate: LocalDate,
    val weekEndDate: LocalDate,
    val session: CurrentWeekSessionDetailView?,
)

data class CurrentWeekSessionDetailView(
    val sessionId: Long,
    val name: String,
    val date: LocalDate,
    val startTime: LocalTime,
    val location: String?,
    val attendanceStatus: CurrentWeekAttendanceStatus,
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
)

fun interface FindCurrentWeekSessionUseCase {
    fun find(userId: UserId): CurrentWeekSessionView
}

interface CurrentWeekSessionQueryPort {
    fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId>

    fun findActiveSessions(
        generationId: GenerationId,
        startsAtInclusive: Instant,
        startsAtExclusive: Instant,
    ): List<GenerationSession>

    fun findMembershipStatus(userId: UserId, generationId: GenerationId): MembershipStatus?
}

class CurrentWeekSessionService(
    private val port: CurrentWeekSessionQueryPort,
    private val clock: Clock,
) : FindCurrentWeekSessionUseCase {
    override fun find(userId: UserId): CurrentWeekSessionView {
        val now = clock.instant()
        val today = now.atZone(SESSION_ZONE).toLocalDate()
        val weekStartDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val weekEndDate = weekStartDate.plusDays(6)
        val generationIds = port.findActiveGenerationIds(today)
        if (generationIds.size > 1) throw ActiveGenerationConflictException()
        val generationId = generationIds.singleOrNull() ?: throw CurrentGenerationNotFoundException()

        val saturdayStart = weekEndDate.atStartOfDay(SESSION_ZONE).toInstant()
        val saturdayEnd = weekEndDate.plusDays(1).atStartOfDay(SESSION_ZONE).toInstant()
        val sessions = port.findActiveSessions(generationId, saturdayStart, saturdayEnd)
        if (sessions.size > 1) throw CurrentWeekSessionConflictException()
        val session = sessions.singleOrNull()
            ?: return CurrentWeekSessionView(weekStartDate, weekEndDate, null)
        val attendanceStatus = attendanceStatus(
            eligible = port.findMembershipStatus(userId, generationId) == MembershipStatus.PLAYER,
            session = session,
            now = now,
        )
        val startsAt = session.startsAt.atZone(SESSION_ZONE)
        return CurrentWeekSessionView(
            weekStartDate = weekStartDate,
            weekEndDate = weekEndDate,
            session = CurrentWeekSessionDetailView(
                sessionId = requireNotNull(session.id).value,
                name = session.name,
                date = startsAt.toLocalDate(),
                startTime = startsAt.toLocalTime(),
                location = session.location?.name,
                roadAddress = session.location?.roadAddress,
                latitude = session.location?.latitude,
                longitude = session.location?.longitude,
                detailAddress = session.location?.detailAddress,
                attendanceStatus = attendanceStatus,
            ),
        )
    }

    private fun attendanceStatus(
        eligible: Boolean,
        session: GenerationSession,
        now: Instant,
    ): CurrentWeekAttendanceStatus = when {
        !eligible -> CurrentWeekAttendanceStatus.NOT_ELIGIBLE
        now >= session.startsAt.minusSeconds(ATTENDANCE_OPEN_BEFORE_SECONDS) && now < session.endsAt ->
            CurrentWeekAttendanceStatus.AVAILABLE
        else -> CurrentWeekAttendanceStatus.NOT_OPEN
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        const val ATTENDANCE_OPEN_BEFORE_SECONDS = 20L * 60L
    }
}
