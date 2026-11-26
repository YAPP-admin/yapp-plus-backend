package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.user.UserId

data class LatestAttendanceReport(val type: AttendanceReportType?, val reason: String?)

fun interface GetCurrentWeekAttendanceReportUseCase {
    fun getCurrentWeekAttendanceReport(userId: UserId): LatestAttendanceReport
}

fun interface AttendanceReportQueryPort {
    fun findCurrentWeekReport(userId: UserId): LatestAttendanceReport
}
