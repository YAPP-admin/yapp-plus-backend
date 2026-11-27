package backend.yappplus.attendance.application

import backend.yappplus.attendance.application.port.TransactionRunner

class AttendanceReportCommandService(
    private val port: AttendanceReportCommandPort,
    private val transactionRunner: TransactionRunner,
) : SubmitAttendanceReportUseCase {
    override fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted =
        transactionRunner.required {
            port.submit(command.userId, command.selection)
        }
}
