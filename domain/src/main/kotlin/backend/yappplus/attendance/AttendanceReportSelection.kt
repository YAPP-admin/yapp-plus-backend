package backend.yappplus.attendance

/**
 * A report has one shared reason. Each selected type is still matched independently
 * against the corresponding attendance incident.
 */
class AttendanceReportSelection private constructor(
    val types: Set<AttendanceReportType>,
    val reason: AttendanceReportReason,
) {
    companion object {
        fun of(types: List<AttendanceReportType>, reason: String): AttendanceReportSelection {
            require(types.isNotEmpty()) { "Select at least one attendance report type." }
            val selected = types.toSet()
            require(selected.size == types.size) { "Attendance report types must not be repeated." }
            require(AttendanceReportType.ABSENT !in selected || selected.size == 1) {
                "An absence report cannot be combined with other report types."
            }
            return AttendanceReportSelection(selected, AttendanceReportReason(reason))
        }
    }
}
