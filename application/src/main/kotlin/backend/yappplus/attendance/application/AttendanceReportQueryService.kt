package backend.yappplus.attendance.application

import backend.yappplus.user.UserId

class AttendanceReportQueryService(private val port: AttendanceReportQueryPort) : GetCurrentWeekAttendanceReportUseCase {
    override fun getCurrentWeekAttendanceReport(userId: UserId): LatestAttendanceReport = port.findCurrentWeekReport(userId)
}
