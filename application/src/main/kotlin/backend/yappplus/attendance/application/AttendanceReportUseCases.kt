package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportReason
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import java.time.Instant

data class SubmitAttendanceReportCommand(
    val userId: UserId,
    val type: AttendanceReportType,
    val reason: String,
) {
    init { AttendanceReportReason(reason) }
}

data class AttendanceReportSubmitted(
    val sessionId: SessionId,
    val submittedAt: Instant,
)

fun interface SubmitAttendanceReportUseCase {
    fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted
}

interface AttendanceReportCommandPort {
    fun submit(
        userId: UserId,
        type: AttendanceReportType,
        reason: String?,
    ): AttendanceReportSubmitted
}
