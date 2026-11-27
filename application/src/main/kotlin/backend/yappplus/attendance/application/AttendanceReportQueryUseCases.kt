package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.user.UserId
import java.time.Instant

data class LatestAttendanceReport(
    val type: AttendanceReportType?,
    val reason: String?,
    val reportId: Long? = null,
    val types: List<AttendanceReportType> = listOfNotNull(type),
    val submittedAt: Instant? = null,
)

fun interface GetCurrentWeekAttendanceReportUseCase {
    fun getCurrentWeekAttendanceReport(userId: UserId): LatestAttendanceReport
}

fun interface AttendanceReportQueryPort {
    fun findCurrentWeekReport(userId: UserId): LatestAttendanceReport
}
