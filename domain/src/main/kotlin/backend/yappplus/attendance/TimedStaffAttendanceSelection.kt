package backend.yappplus.attendance

import java.time.Instant

enum class StaffAttendanceSelection {
    UNDECIDED, PRESENT, LATE, EARLY_LEAVE, ABSENT, EXCUSED_ABSENCE,
}

data class TimedStaffAttendanceSelection(
    val statuses: Set<StaffAttendanceSelection>,
    val changedAt: Instant,
) {
    init {
        require(statuses.isNotEmpty() && (statuses.size == 1 ||
            statuses == setOf(StaffAttendanceSelection.LATE, StaffAttendanceSelection.EARLY_LEAVE))) {
            "Select one status or combine only LATE and EARLY_LEAVE."
        }
    }
}
