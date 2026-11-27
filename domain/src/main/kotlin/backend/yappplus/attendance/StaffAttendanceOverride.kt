package backend.yappplus.attendance

import java.time.Instant

enum class StaffAttendanceSelection(
    val presence: AttendancePresenceStatus,
    val deduction: Int,
    val incident: AttendanceScoreIncidentType? = null,
) {
    PRESENT(AttendancePresenceStatus.PRESENT, 0),
    ABSENT(AttendancePresenceStatus.ABSENT, -12, AttendanceScoreIncidentType.ABSENT),
    UNEXCUSED_ABSENT(AttendancePresenceStatus.ABSENT, -20, AttendanceScoreIncidentType.ABSENT),
    LATE_ONE_HOUR(AttendancePresenceStatus.LATE_ONE_HOUR, -4, AttendanceScoreIncidentType.LATE),
    LATE_THREE_HOUR(AttendancePresenceStatus.LATE_THREE_HOUR, -8, AttendanceScoreIncidentType.LATE),
    UNEXCUSED_LATE_ONE_HOUR(AttendancePresenceStatus.LATE_ONE_HOUR, -10, AttendanceScoreIncidentType.LATE),
    UNEXCUSED_LATE_THREE_HOUR(AttendancePresenceStatus.LATE_THREE_HOUR, -14, AttendanceScoreIncidentType.LATE),
    EARLY_LEAVE_ONE_HOUR(AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, -4, AttendanceScoreIncidentType.EARLY_LEAVE),
    EARLY_LEAVE_THREE_HOUR(AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR, -8, AttendanceScoreIncidentType.EARLY_LEAVE),
    UNEXCUSED_EARLY_LEAVE_ONE_HOUR(AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, -10, AttendanceScoreIncidentType.EARLY_LEAVE),
    UNEXCUSED_EARLY_LEAVE_THREE_HOUR(AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR, -14, AttendanceScoreIncidentType.EARLY_LEAVE),
}

data class StaffAttendanceOverride(val statuses: Set<StaffAttendanceSelection>, val changedAt: Instant) {
    init {
        require(statuses.size == 1 || statuses.map { it.incident }.toSet() ==
            setOf(AttendanceScoreIncidentType.LATE, AttendanceScoreIncidentType.EARLY_LEAVE) && statuses.size == 2) {
            "Select one status, or one late and one early-leave status."
        }
    }

    val presence: AttendancePresenceStatus
        get() = (statuses.firstOrNull { it.incident == AttendanceScoreIncidentType.LATE } ?: statuses.single()).presence
}
