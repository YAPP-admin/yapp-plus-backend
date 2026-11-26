package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportSubmissionWindow
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportEditPort
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportNotFoundException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.EditAttendanceReportCommand
import backend.yappplus.attendance.application.EditedAttendanceReport
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
internal class PostgresAttendanceReportEditAdapter(
    private val jdbc: JdbcTemplate,
    private val timeSource: AttendanceReportTimeSource,
    private val writer: PostgresAttendanceReportBundleWriter,
) : AttendanceReportEditPort {
    @Transactional
    override fun replace(command: EditAttendanceReportCommand): EditedAttendanceReport = try {
        val scope = jdbc.query(
            """
            SELECT r.generation_id, r.session_id, r.membership_id
            FROM attendance_report_submissions r
            JOIN memberships m ON m.id = r.membership_id AND m.generation_id = r.generation_id
            WHERE r.id = ? AND m.user_id = ?
            """.trimIndent(), { rs, _ -> Scope(rs.getLong(1), rs.getLong(2), rs.getLong(3)) },
            command.reportId, command.userId.value,
        ).singleOrNull() ?: throw AttendanceReportNotFoundException()

        // The session lock serializes edit, registration, attendance changes and closing.
        val window = jdbc.query(
            """
            SELECT starts_at, attendance_closed_at FROM sessions
            WHERE id = ? AND generation_id = ? AND deleted_at IS NULL FOR UPDATE
            """.trimIndent(), { rs, _ -> Window(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2)?.toInstant()) },
            scope.sessionId, scope.generationId,
        ).singleOrNull() ?: throw AttendanceReportNotFoundException()

        val status = jdbc.query(
            "SELECT status FROM memberships WHERE id = ? AND generation_id = ? AND user_id = ? FOR SHARE",
            { rs, _ -> rs.getString(1) }, scope.membershipId, scope.generationId, command.userId.value,
        ).singleOrNull()
        if (status != "PLAYER") throw AttendanceReportNotEligibleException()

        val current = jdbc.findActiveAttendanceReport(scope.generationId, scope.sessionId, scope.membershipId)
        val latest = current.firstOrNull()?.takeIf { it.reportId == command.reportId } ?: throw AttendanceReportNotFoundException()
        val actual = jdbc.query(
            "SELECT checked_in_at, early_leave_at FROM attendance_records WHERE session_id = ? AND membership_id = ? FOR UPDATE",
            { rs, _ -> Actual(rs.getTimestamp(1) != null, rs.getTimestamp(2) != null) }, scope.sessionId, scope.membershipId,
        ).singleOrNull()
        val now = timeSource.now()
        if (!AttendanceReportSubmissionWindow.isOpen(window.startsAt, window.closedAt, now)) {
            throw AttendanceReportWindowClosedException()
        }
        val selected = command.selection.types
        if (actual?.hasCheckedIn == true && selected.any { it != AttendanceReportType.EARLY_LEAVE }) {
            throw AttendanceReportBlockedByCodeAuthenticationException()
        }
        if (actual?.hasLeft == true && AttendanceReportType.EARLY_LEAVE in selected) {
            throw AttendanceReportWindowClosedException()
        }
        val sameSelection = latest.reason == command.selection.reason.value && current.map { it.type }.toSet() == selected
        // A legacy GET displays one type, but older legacy types can still affect scores before adoption.
        val unchanged = sameSelection && (!latest.legacy || !hasOtherLegacyTypes(scope, latest.type))
        if (unchanged) {
            EditedAttendanceReport(command.reportId, scope.sessionId, latest.submittedAt)
        } else {
            writer.append(scope.generationId, scope.sessionId, scope.membershipId, command.selection, now, command.reportId)
            EditedAttendanceReport(command.reportId, scope.sessionId, now)
        }
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    private fun hasOtherLegacyTypes(scope: Scope, displayed: AttendanceReportType): Boolean = jdbc.queryForObject(
        """
        SELECT EXISTS (
            SELECT 1 FROM attendance_report_submissions
            WHERE generation_id = ? AND session_id = ? AND membership_id = ?
              AND bundle_revision_id IS NULL
              AND CASE WHEN report_type IN ('ONE_HOUR_LATE', 'THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END <> ?
        )
        """.trimIndent(), Boolean::class.java, scope.generationId, scope.sessionId, scope.membershipId, displayed.name,
    ) == true

    private data class Scope(val generationId: Long, val sessionId: Long, val membershipId: Long)
    private data class Window(val startsAt: Instant, val closedAt: Instant?)
    private data class Actual(val hasCheckedIn: Boolean, val hasLeft: Boolean)
}
