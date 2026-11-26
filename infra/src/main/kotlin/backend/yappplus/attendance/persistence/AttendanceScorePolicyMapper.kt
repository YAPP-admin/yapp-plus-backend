package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.TimedStaffAttendanceSelection
import java.sql.ResultSet
import backend.yappplus.attendance.application.AttendancePersistenceException

/** A left-joined missing record has the original policy; unknown stored values fail closed. */
internal fun attendanceScorePolicyVersion(value: Int?): AttendanceScorePolicyVersion = when (value) {
    null, 1 -> AttendanceScorePolicyVersion.LEGACY
    2 -> AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS
    3 -> AttendanceScorePolicyVersion.STAFF_TIMED_SELECTION
    else -> throw AttendancePersistenceException(IllegalStateException("Unknown staff override score policy version."))
}


internal fun ResultSet.timedStaffSelection(): TimedStaffAttendanceSelection? {
    val raw = getString("staff_timed_selection") ?: return null
    return TimedStaffAttendanceSelection(
        decodeStaffSelection(raw),
        getTimestamp("staff_override_at").toInstant(),
    )
}

internal fun decodeStaffSelection(raw: String?): Set<StaffAttendanceSelection> =
    raw?.split(',')?.map(StaffAttendanceSelection::valueOf)?.toSet().orEmpty()

internal fun TimedStaffAttendanceSelection.toStoredSelection(): String =
    statuses.sortedBy(StaffAttendanceSelection::ordinal).joinToString(",") { it.name }
