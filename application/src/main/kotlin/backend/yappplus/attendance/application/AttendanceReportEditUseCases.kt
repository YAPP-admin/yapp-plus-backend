package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportSelection
import backend.yappplus.user.UserId
import java.time.Instant

data class EditAttendanceReportCommand(
    val userId: UserId,
    val reportId: Long,
    val selection: AttendanceReportSelection,
) {
    init { require(reportId > 0) }
}

data class EditedAttendanceReport(val reportId: Long, val sessionId: Long, val submittedAt: Instant)

fun interface EditAttendanceReportUseCase {
    fun edit(command: EditAttendanceReportCommand): EditedAttendanceReport
}

fun interface AttendanceReportEditPort {
    fun replace(command: EditAttendanceReportCommand): EditedAttendanceReport
}

class AttendanceReportEditService(private val port: AttendanceReportEditPort) : EditAttendanceReportUseCase {
    override fun edit(command: EditAttendanceReportCommand): EditedAttendanceReport = port.replace(command)
}

class AttendanceReportNotFoundException : AttendanceApplicationException("Attendance report was not found.")
