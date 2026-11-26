package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportQueryPort
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.LatestAttendanceReport
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.session.application.CurrentGenerationNotFoundException
import backend.yappplus.session.application.CurrentSessionSelector
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.SessionPersistenceException
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

@Repository
internal class PostgresAttendanceReportQueryAdapter(
    private val jdbc: JdbcTemplate,
    private val timeSource: AttendanceReportTimeSource,
    currentWeekSessions: CurrentWeekSessionQueryPort,
) : AttendanceReportQueryPort {
    private val selector = CurrentSessionSelector(currentWeekSessions)

    @Transactional(readOnly = true)
    override fun findCurrentWeekReport(userId: UserId): LatestAttendanceReport = try {
        val selection = selector.select(timeSource.now())
        val sessionId = selection.session?.id?.value ?: throw AttendanceReportSessionNotFoundException()
        val membershipId = jdbc.query(
            "SELECT id FROM memberships WHERE generation_id = ? AND user_id = ? AND status = 'PLAYER'",
            { rs, _ -> rs.getLong(1) }, selection.generationId.value, userId.value,
        ).singleOrNull() ?: throw AttendanceReportNotEligibleException()
        jdbc.query(
            """SELECT report_type, reason FROM active_attendance_report_submissions
               WHERE generation_id = ? AND session_id = ? AND membership_id = ?
               ORDER BY submitted_at DESC, id DESC LIMIT 1""",
            { rs, _ ->
                val type = when (val raw = rs.getString("report_type")) {
                    "ONE_HOUR_LATE", "THREE_HOUR_LATE" -> AttendanceReportType.LATE
                    else -> AttendanceReportType.valueOf(raw)
                }
                LatestAttendanceReport(type, rs.getString("reason"))
            }, selection.generationId.value, sessionId, membershipId,
        ).singleOrNull() ?: LatestAttendanceReport(null, null)
    } catch (_: CurrentGenerationNotFoundException) {
        throw AttendanceReportSessionNotFoundException()
    } catch (_: ActiveGenerationConflictException) {
        throw AttendanceReportSessionConflictException()
    } catch (exception: SessionPersistenceException) {
        throw AttendancePersistenceException(exception)
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }
}
