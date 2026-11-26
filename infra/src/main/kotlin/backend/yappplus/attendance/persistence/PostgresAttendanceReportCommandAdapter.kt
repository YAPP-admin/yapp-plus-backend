package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportSelection
import backend.yappplus.attendance.AttendanceReportSubmissionWindow
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportAlreadyExistsException
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.AttendanceReportSubmitted
import backend.yappplus.session.SessionId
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
import java.time.Instant

@Repository
internal class PostgresAttendanceReportCommandAdapter(
    private val jdbc: JdbcTemplate,
    private val timeSource: AttendanceReportTimeSource,
    private val bundles: PostgresAttendanceReportBundleWriter,
    currentWeekSessions: CurrentWeekSessionQueryPort,
) : AttendanceReportCommandPort {
    private val selector = CurrentSessionSelector(currentWeekSessions)

    @Transactional
    override fun submit(userId: UserId, selection: AttendanceReportSelection): AttendanceReportSubmitted = translate {
        val target = targetAt(databaseNow())
        val window = lockSession(target.sessionId)
        val membershipId = jdbc.query(
            "SELECT id FROM memberships WHERE generation_id = ? AND user_id = ? AND status = 'PLAYER' FOR SHARE",
            { rs, _ -> rs.getLong(1) }, target.generationId, userId.value,
        ).singleOrNull() ?: throw AttendanceReportNotEligibleException()
        val actual = jdbc.query(
            "SELECT checked_in_at, early_leave_at FROM attendance_records WHERE session_id = ? AND membership_id = ? FOR UPDATE",
            { rs, _ -> Actual(rs.getTimestamp(1)?.toInstant(), rs.getTimestamp(2)?.toInstant()) },
            target.sessionId, membershipId,
        ).singleOrNull()
        // Read wall-clock time after every potentially blocking row lock, not before waiting.
        val submittedAt = databaseNow()
        val currentTarget = try {
            targetAt(submittedAt)
        } catch (_: AttendanceReportSessionNotFoundException) {
            throw AttendanceReportSessionChangedException()
        } catch (_: AttendanceReportSessionConflictException) {
            throw AttendanceReportSessionChangedException()
        }
        if (currentTarget != target) throw AttendanceReportSessionChangedException()
        if (!AttendanceReportSubmissionWindow.isOpen(window.startsAt, window.closedAt, submittedAt)) {
            throw AttendanceReportWindowClosedException()
        }
        if ((AttendanceReportType.LATE in selection.types || AttendanceReportType.ABSENT in selection.types) && actual?.checkedInAt != null) {
            throw AttendanceReportBlockedByCodeAuthenticationException()
        }
        if (AttendanceReportType.EARLY_LEAVE in selection.types && actual?.earlyLeaveAt != null) {
            throw AttendanceReportWindowClosedException()
        }
        val existingReport = jdbc.queryForObject(
            """SELECT EXISTS (
                   SELECT 1 FROM attendance_report_submissions
                   WHERE generation_id = ? AND session_id = ? AND membership_id = ?
               )""", Boolean::class.java, target.generationId, target.sessionId, membershipId,
        ) == true
        if (existingReport) throw AttendanceReportAlreadyExistsException()

        val reportId = bundles.append(target.generationId, target.sessionId, membershipId, selection, submittedAt)
        AttendanceReportSubmitted(SessionId(target.sessionId), submittedAt, reportId)
    }

    private fun databaseNow(): Instant = timeSource.now()

    private fun targetAt(at: Instant): Target = try {
        val selection = selector.select(at)
        val session = selection.session ?: throw AttendanceReportSessionNotFoundException()
        Target(requireNotNull(session.id).value, selection.generationId.value, session.startsAt, session.endsAt)
    } catch (_: CurrentGenerationNotFoundException) {
        throw AttendanceReportSessionNotFoundException()
    } catch (_: ActiveGenerationConflictException) {
        throw AttendanceReportSessionConflictException()
    } catch (exception: SessionPersistenceException) {
        throw AttendancePersistenceException(exception)
    }

    private fun lockSession(sessionId: Long): ReportWindow = jdbc.queryForObject(
        "SELECT starts_at, attendance_closed_at FROM sessions WHERE id = ? FOR UPDATE",
        { rs, _ -> ReportWindow(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2)?.toInstant()) }, sessionId,
    )!!

    private data class Target(val sessionId: Long, val generationId: Long, val startsAt: Instant, val endsAt: Instant)
    private data class ReportWindow(val startsAt: Instant, val closedAt: Instant?)
    private data class Actual(val checkedInAt: Instant?, val earlyLeaveAt: Instant?)
}

private inline fun <T> translate(block: () -> T): T = try { block() } catch (e: DataAccessException) {
    throw AttendancePersistenceException(e)
}
