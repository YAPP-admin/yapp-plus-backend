package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportSubmissionWindow
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.AttendanceReportSubmitted
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

@Repository
internal class PostgresAttendanceReportCommandAdapter(
    private val jdbc: JdbcTemplate,
    private val timeSource: AttendanceReportTimeSource,
    private val events: PostgresAttendanceEventAdapter,
) : AttendanceReportCommandPort {
    @Transactional
    override fun submit(userId: UserId, type: AttendanceReportType, reason: String?): AttendanceReportSubmitted = translate {
        if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM memberships WHERE user_id = ? AND status = 'PLAYER')", Boolean::class.java, userId.value) != true) throw AttendanceReportNotEligibleException()
        val target = targetAt(userId, databaseNow())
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
            targetAt(userId, submittedAt)
        } catch (_: AttendanceReportSessionNotFoundException) {
            throw AttendanceReportSessionChangedException()
        } catch (_: AttendanceReportSessionConflictException) {
            throw AttendanceReportSessionChangedException()
        }
        if (currentTarget != target) throw AttendanceReportSessionChangedException()
        if (!AttendanceReportSubmissionWindow.isOpen(window.startsAt, window.closedAt, submittedAt)) {
            throw AttendanceReportWindowClosedException()
        }
        if ((type == AttendanceReportType.LATE || type == AttendanceReportType.ABSENT) && actual?.checkedInAt != null) {
            throw AttendanceReportBlockedByCodeAuthenticationException()
        }
        if (type == AttendanceReportType.EARLY_LEAVE && actual?.earlyLeaveAt != null) {
            throw AttendanceReportWindowClosedException()
        }
        val submissionId = jdbc.queryForObject(
            """INSERT INTO attendance_report_submissions(generation_id, session_id, membership_id, report_type, reason, submitted_at)
               VALUES (?, ?, ?, ?, ?, ?) RETURNING id""", Long::class.java,
            target.generationId, target.sessionId, membershipId, type.name, reason, Timestamp.from(submittedAt),
        )!!
        events.reportSubmitted(submissionId)
        AttendanceReportSubmitted(SessionId(target.sessionId), submittedAt)
    }

    private fun databaseNow(): Instant = timeSource.now()

    private fun targetAt(userId: UserId, at: Instant): Target {
        val today = at.atZone(SEOUL).toLocalDate()
        val saturday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
        val first = candidates(saturday, userId)
        val targetDate = if (today.dayOfWeek == DayOfWeek.SATURDAY &&
            (first.isEmpty() || at.isAfter(first.singleOrConflict().endsAt))
        ) saturday.plusWeeks(1) else saturday
        return if (targetDate == saturday) first.singleOrConflict() else candidates(targetDate, userId).singleOrConflict()
    }

    private fun candidates(date: LocalDate, userId: UserId): List<Target> = jdbc.query(
        """SELECT s.id, s.generation_id, s.starts_at, s.ends_at
           FROM sessions s JOIN generations g ON g.id = s.generation_id
           JOIN memberships m ON m.generation_id = g.id AND m.user_id = ? AND m.status = 'PLAYER'
           WHERE s.deleted_at IS NULL
             AND (s.starts_at AT TIME ZONE 'Asia/Seoul')::date = ?
             AND g.activity_started_at <= ? AND g.activity_ended_at >= ?
           ORDER BY s.id""",
        { rs, _ -> Target(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant()) }, userId.value, date, date, date,
    )

    private fun lockSession(sessionId: Long): ReportWindow = jdbc.queryForObject(
        "SELECT starts_at, attendance_closed_at FROM sessions WHERE id = ? FOR UPDATE",
        { rs, _ -> ReportWindow(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2)?.toInstant()) }, sessionId,
    )!!

    private fun List<Target>.singleOrConflict(): Target = when (size) {
        0 -> throw AttendanceReportSessionNotFoundException()
        1 -> single()
        else -> throw AttendanceReportSessionConflictException()
    }

    private data class Target(val sessionId: Long, val generationId: Long, val startsAt: Instant, val endsAt: Instant)
    private data class ReportWindow(val startsAt: Instant, val closedAt: Instant?)
    private data class Actual(val checkedInAt: Instant?, val earlyLeaveAt: Instant?)
    private companion object { val SEOUL: ZoneId = ZoneId.of("Asia/Seoul") }
}

private inline fun <T> translate(block: () -> T): T = try { block() } catch (e: DataAccessException) {
    throw AttendancePersistenceException(e)
}
