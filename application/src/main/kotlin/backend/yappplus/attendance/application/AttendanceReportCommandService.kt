package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.port.TransactionRunner

class AttendanceReportCommandService(
    private val port: AttendanceReportCommandPort,
    private val transactionRunner: TransactionRunner,
) : SubmitAttendanceReportUseCase {
    override fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted {
        require(command.type in setOf(
            AttendanceReportType.LATE,
            AttendanceReportType.EARLY_LEAVE,
            AttendanceReportType.ABSENT,
        )) { "Unsupported attendance report type." }
        require(command.reason == null || command.reason.length <= 30) {
            "Attendance report reason must be 30 characters or fewer."
        }
        return transactionRunner.required {
            port.submit(command.userId, command.type, command.reason)
        }
    }
}
