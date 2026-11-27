package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportSelection
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import java.time.Instant

data class SubmitAttendanceReportCommand(
    val userId: UserId,
    val selection: AttendanceReportSelection,
)

data class AttendanceReportSubmitted(
    val sessionId: SessionId,
    val submittedAt: Instant,
    val reportId: Long,
)

fun interface SubmitAttendanceReportUseCase {
    fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted
}

interface AttendanceReportCommandPort {
    fun submit(
        userId: UserId,
        selection: AttendanceReportSelection,
    ): AttendanceReportSubmitted
}
