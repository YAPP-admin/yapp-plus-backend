package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.application.AttendancePersistenceException

/** A left-joined missing record has the original policy; unknown stored values fail closed. */
internal fun attendanceScorePolicyVersion(value: Int?): AttendanceScorePolicyVersion = when (value) {
    null, 1 -> AttendanceScorePolicyVersion.LEGACY
    2 -> AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS
    else -> throw AttendancePersistenceException(IllegalStateException("Unknown staff override score policy version."))
}
