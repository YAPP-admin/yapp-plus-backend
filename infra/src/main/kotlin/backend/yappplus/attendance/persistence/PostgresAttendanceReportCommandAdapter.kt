package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.AttendanceReportSubmitted
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@Repository
internal class PostgresAttendanceReportCommandAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : AttendanceReportCommandPort {
    override fun submit(
        userId: UserId,
        type: AttendanceReportType,
        reason: String?,
        weekStartDate: LocalDate,
        submittedAt: Instant,
        sessionEndExclusive: Instant,
    ): AttendanceReportSubmitted = translate {
        val target = jdbcTemplate.query(
            """
            SELECT s.id, s.ends_at, m.id AS membership_id, ar.checked_in_at
            FROM generations g
            JOIN sessions s ON s.generation_id = g.id
              AND s.deleted_at IS NULL
              AND s.starts_at >= (?::date + INTERVAL '6 days')
              AND s.starts_at < (?::date + INTERVAL '7 days')
            JOIN memberships m ON m.generation_id = g.id AND m.user_id = ? AND m.status = 'PLAYER'
            LEFT JOIN attendance_records ar ON ar.session_id = s.id AND ar.membership_id = m.id
            WHERE g.activity_started_at <= ?::date
              AND g.activity_ended_at >= ?::date
            ORDER BY s.id
            LIMIT 1
            FOR UPDATE OF s, m
            """.trimIndent(),
            { rs, _ -> Target(rs.getLong("id"), rs.getTimestamp("ends_at").toInstant(), rs.getObject("membership_id", Long::class.java), rs.getTimestamp("checked_in_at")?.toInstant()) },
            weekStartDate, weekStartDate, userId.value, weekStartDate, weekStartDate,
        ).singleOrNull() ?: throw AttendanceReportSessionNotFoundException()
        if (target.membershipId == null) throw AttendanceReportNotEligibleException()
        if (!submittedAt.isBefore(target.endsAt) || submittedAt.isBefore(weekStartDate.atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toInstant())) {
            throw AttendanceReportWindowClosedException()
        }
        if (target.checkedInAt != null) throw AttendanceReportBlockedByCodeAuthenticationException()
        jdbcTemplate.update(
            """
            INSERT INTO attendance_report_submissions(generation_id, session_id, membership_id, report_type, reason, submitted_at)
            SELECT s.generation_id, ?, ?, ?, ?, ?
            FROM sessions s WHERE s.id = ?
            """.trimIndent(),
            target.sessionId, target.membershipId, type.name, reason, Timestamp.from(submittedAt), target.sessionId,
        )
        AttendanceReportSubmitted(SessionId(target.sessionId), submittedAt)
    }

    private data class Target(val sessionId: Long, val endsAt: Instant, val membershipId: Long?, val checkedInAt: Instant?)
}

private inline fun <T> translate(block: () -> T): T = try { block() } catch (e: DataAccessException) {
    throw backend.yappplus.attendance.application.AttendancePersistenceException(e)
}
