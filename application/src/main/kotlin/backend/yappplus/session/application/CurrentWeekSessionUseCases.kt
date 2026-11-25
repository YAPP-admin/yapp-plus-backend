package backend.yappplus.session.application

import backend.yappplus.attendance.AttendanceVerificationWindow
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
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
    CHECKED_IN,
    PENDING_APPROVAL,
}

data class CurrentWeekSessionView(
    val weekStartDate: LocalDate,
    val weekEndDate: LocalDate,
    val session: CurrentWeekSessionDetailView?,
)

data class CurrentWeekSessionDetailView(
    val sessionId: Long,
    val type: SessionType,
    val name: String,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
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

data class CurrentWeekAttendanceSnapshot(
    val membershipStatus: MembershipStatus?,
    val checkedIn: Boolean,
    val pendingTeamApproval: Boolean = false,
    val staffOverrideStatus: AttendancePresenceStatus? = null,
)

interface CurrentWeekSessionQueryPort {
    fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId>

    fun findActiveSessions(
        generationId: GenerationId,
        startsAtInclusive: Instant,
        startsAtExclusive: Instant,
    ): List<GenerationSession>

    /** The first non-deleted session starting at or after notBefore, ordered by start and ID. */
    fun findNextSession(generationId: GenerationId, notBefore: Instant): GenerationSession?

    fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId): CurrentWeekAttendanceSnapshot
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

        val todayStart = today.atStartOfDay(SESSION_ZONE).toInstant()
        val tomorrowStart = today.plusDays(1).atStartOfDay(SESSION_ZONE).toInstant()
        val todaySessions = port.findActiveSessions(generationId, todayStart, tomorrowStart)
        val session = selectToday(todaySessions, now) ?: port.findNextSession(generationId, now)
            ?: return CurrentWeekSessionView(weekStartDate, weekEndDate, null)
        val attendance = port.findAttendance(userId, generationId, requireNotNull(session.id))
        val attendanceStatus = attendanceStatus(
            eligible = attendance.membershipStatus == MembershipStatus.PLAYER,
            checkedIn = attendance.checkedIn,
            pendingTeamApproval = attendance.pendingTeamApproval,
            session = session,
            now = now,
            staffOverrideStatus = attendance.staffOverrideStatus,
        )
        val startsAt = session.startsAt.atZone(SESSION_ZONE)
        return CurrentWeekSessionView(
            weekStartDate = weekStartDate,
            weekEndDate = weekEndDate,
            session = CurrentWeekSessionDetailView(
                sessionId = requireNotNull(session.id).value,
                type = session.type,
                name = session.name,
                date = startsAt.toLocalDate(),
                startTime = startsAt.toLocalTime(),
                endTime = session.endsAt.atZone(SESSION_ZONE).toLocalTime(),
                location = session.location?.name,
                roadAddress = session.location?.roadAddress,
                latitude = session.location?.latitude,
                longitude = session.location?.longitude,
                detailAddress = session.location?.detailAddress,
                attendanceStatus = attendanceStatus,
            ),
        )
    }

    private fun selectToday(sessions: List<GenerationSession>, now: Instant): GenerationSession? {
        val byStartAndId = compareBy<GenerationSession> { it.startsAt }.thenBy { requireNotNull(it.id).value }
        return sessions.filter { !now.isBefore(it.startsAt) && now.isBefore(it.endsAt) }
            .maxWithOrNull(byStartAndId)
            ?: sessions.filter { now.isBefore(it.startsAt) }.minWithOrNull(byStartAndId)
            ?: sessions.filter { !now.isBefore(it.endsAt) }.maxWithOrNull(
                compareBy<GenerationSession> { it.endsAt }.thenBy { it.startsAt }.thenBy { requireNotNull(it.id).value },
            )
    }

    private fun attendanceStatus(
        eligible: Boolean,
        checkedIn: Boolean,
        pendingTeamApproval: Boolean,
        session: GenerationSession,
        now: Instant,
        staffOverrideStatus: AttendancePresenceStatus?,
    ): CurrentWeekAttendanceStatus = when {
        !eligible -> CurrentWeekAttendanceStatus.NOT_ELIGIBLE
        staffOverrideStatus in setOf(AttendancePresenceStatus.PRESENT, AttendancePresenceStatus.LATE_ONE_HOUR,
            AttendancePresenceStatus.LATE_THREE_HOUR, AttendancePresenceStatus.EARLY_LEAVE,
            AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR) -> CurrentWeekAttendanceStatus.CHECKED_IN
        staffOverrideStatus in setOf(AttendancePresenceStatus.ABSENT, AttendancePresenceStatus.EXCUSED_ABSENCE) -> CurrentWeekAttendanceStatus.NOT_OPEN
        checkedIn -> CurrentWeekAttendanceStatus.CHECKED_IN
        session.type == SessionType.TEAM && pendingTeamApproval -> CurrentWeekAttendanceStatus.PENDING_APPROVAL
        AttendanceVerificationWindow.isOpen(session.startsAt, session.endsAt, now) ->
            CurrentWeekAttendanceStatus.AVAILABLE
        else -> CurrentWeekAttendanceStatus.NOT_OPEN
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
