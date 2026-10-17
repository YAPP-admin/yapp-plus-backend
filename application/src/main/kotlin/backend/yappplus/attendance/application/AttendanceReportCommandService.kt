package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.port.TransactionRunner
import java.time.Clock
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class AttendanceReportCommandService(
    private val port: AttendanceReportCommandPort,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock,
) : SubmitAttendanceReportUseCase {
    override fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted {
        require(command.type in setOf(
            AttendanceReportType.ONE_HOUR_LATE,
            AttendanceReportType.THREE_HOUR_LATE,
            AttendanceReportType.EARLY_LEAVE,
            AttendanceReportType.ABSENT,
        )) { "Unsupported attendance report type." }
        require(command.reason == null || command.reason.length <= 30) {
            "Attendance report reason must be 30 characters or fewer."
        }
        val now = clock.instant()
        val today = now.atZone(ZONE).toLocalDate()
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        return transactionRunner.required {
            port.submit(command.userId, command.type, command.reason, weekStart, now, now)
        }
    }

    private companion object { val ZONE = ZoneId.of("Asia/Seoul") }
}
