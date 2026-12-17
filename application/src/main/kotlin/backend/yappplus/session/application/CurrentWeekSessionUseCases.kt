package backend.yappplus.session.application

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.attendance.AttendanceVerificationWindow
import backend.yappplus.attendance.StaffAttendanceOverride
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
    ABSENT,
    REJECTED,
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
    val endDate: LocalDate = date,
    val canSubmitTeamPhoto: Boolean = false,
    val attendanceDisplayStatus: AttendanceDisplayStatus? = null,
)

fun interface FindCurrentWeekSessionUseCase {
    fun find(userId: UserId): CurrentWeekSessionView
}

data class CurrentWeekAttendanceSnapshot(
    val membershipStatus: MembershipStatus?,
    val checkedIn: Boolean,
    val pendingTeamApproval: Boolean = false,
    val staffOverrideStatus: AttendancePresenceStatus? = null,
    val approvedWithoutSelection: Boolean = false,
    val rejectedWithSelection: Boolean = false,
    val teamAcceptsPhoto: Boolean = false,
    val presenceStatus: AttendancePresenceStatus = AttendancePresenceStatus.UNDECIDED,
    val checkedInAt: Instant? = null,
    val earlyLeaveAt: Instant? = null,
    val explicitStaffOverride: StaffAttendanceOverride? = null,
    val normalPresentFromTeamPhoto: Boolean = false,
)

interface CurrentWeekSessionQueryPort {
    fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId>

    /** Sessions overlapping the half-open date range, including sessions that began earlier. */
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
    private val selector = CurrentSessionSelector(port)

    override fun find(userId: UserId): CurrentWeekSessionView {
        val now = clock.instant()
        val today = now.atZone(SESSION_ZONE).toLocalDate()
        val weekStartDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val weekEndDate = weekStartDate.plusDays(6)
        val selection = selector.select(now)
        val generationId = selection.generationId
        val session = selection.session
            ?: return CurrentWeekSessionView(weekStartDate, weekEndDate, null)
        val attendance = port.findAttendance(userId, generationId, requireNotNull(session.id))
        val eligible = attendance.membershipStatus == MembershipStatus.PLAYER
        val attendanceStatus = attendanceStatus(
            eligible = eligible,
            checkedIn = attendance.checkedIn,
            pendingTeamApproval = attendance.pendingTeamApproval,
            approvedWithoutSelection = attendance.approvedWithoutSelection,
            rejectedWithSelection = attendance.rejectedWithSelection,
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
                endDate = session.endsAt.atZone(SESSION_ZONE).toLocalDate(),
                startTime = startsAt.toLocalTime(),
                endTime = session.endsAt.atZone(SESSION_ZONE).toLocalTime(),
                location = session.location?.name,
                roadAddress = session.location?.roadAddress,
                latitude = session.location?.latitude,
                longitude = session.location?.longitude,
                detailAddress = session.location?.detailAddress,
                attendanceStatus = attendanceStatus,
                attendanceDisplayStatus = if (eligible) AttendanceScore.displayStatus(
                    AttendanceScoreInput(
                        startsAt = session.startsAt,
                        endsAt = session.endsAt,
                        status = attendance.presenceStatus,
                        checkedInAt = attendance.checkedInAt,
                        earlyLeaveAt = attendance.earlyLeaveAt,
                        closed = session.attendanceClosedAt != null,
                        staffOverrideStatus = attendance.staffOverrideStatus,
                        explicitStaffOverride = attendance.explicitStaffOverride,
                        normalPresentFromTeamPhoto = attendance.normalPresentFromTeamPhoto,
                    ),
                ) else null,
                canSubmitTeamPhoto = session.type == SessionType.TEAM &&
                    attendance.membershipStatus == MembershipStatus.PLAYER && attendance.teamAcceptsPhoto &&
                    !attendance.approvedWithoutSelection && session.attendanceClosedAt == null &&
                    AttendanceVerificationWindow.isOpen(session.type, session.startsAt, session.endsAt, now),
            ),
        )
    }

    private fun attendanceStatus(
        eligible: Boolean,
        checkedIn: Boolean,
        pendingTeamApproval: Boolean,
        approvedWithoutSelection: Boolean,
        rejectedWithSelection: Boolean,
        session: GenerationSession,
        now: Instant,
        staffOverrideStatus: AttendancePresenceStatus?,
    ): CurrentWeekAttendanceStatus = when {
        !eligible -> CurrentWeekAttendanceStatus.NOT_ELIGIBLE
        staffOverrideStatus in setOf(AttendancePresenceStatus.PRESENT, AttendancePresenceStatus.LATE_ONE_HOUR,
            AttendancePresenceStatus.LATE_THREE_HOUR, AttendancePresenceStatus.EARLY_LEAVE,
            AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR) -> CurrentWeekAttendanceStatus.CHECKED_IN
        session.type == SessionType.TEAM && approvedWithoutSelection && staffOverrideStatus == AttendancePresenceStatus.ABSENT ->
            CurrentWeekAttendanceStatus.ABSENT
        staffOverrideStatus in setOf(AttendancePresenceStatus.ABSENT, AttendancePresenceStatus.EXCUSED_ABSENCE) -> CurrentWeekAttendanceStatus.NOT_OPEN
        checkedIn -> CurrentWeekAttendanceStatus.CHECKED_IN
        session.type == SessionType.TEAM && approvedWithoutSelection -> CurrentWeekAttendanceStatus.ABSENT
        session.type == SessionType.TEAM && pendingTeamApproval -> CurrentWeekAttendanceStatus.PENDING_APPROVAL
        session.type == SessionType.TEAM && rejectedWithSelection -> CurrentWeekAttendanceStatus.REJECTED
        session.attendanceClosedAt == null && AttendanceVerificationWindow.isOpen(session.type, session.startsAt, session.endsAt, now) ->
            CurrentWeekAttendanceStatus.AVAILABLE
        else -> CurrentWeekAttendanceStatus.NOT_OPEN
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
