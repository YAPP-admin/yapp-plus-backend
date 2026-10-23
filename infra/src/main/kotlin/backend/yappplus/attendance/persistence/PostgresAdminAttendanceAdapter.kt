package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AdminAttendanceList
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.session.SessionId
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresAdminAttendanceAdapter(private val jdbc: JdbcTemplate) : AdminAttendancePort {
    override fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int): AdminAttendanceList {
        requireSession(generationId, sessionId)
        val rows = jdbc.query(
            """
            SELECT ar.membership_id, u.name, m.position, r.report_type, r.reason, ar.checked_in_at,
                   ar.presence_status, ar.score_delta, ar.badge_verified_at
            FROM attendance_records ar
            JOIN memberships m ON m.id = ar.membership_id AND m.generation_id = ? AND m.status = 'PLAYER'
            JOIN users u ON u.id = m.user_id
            LEFT JOIN LATERAL (
                SELECT report_type, reason FROM attendance_report_submissions x
                WHERE x.session_id = ar.session_id AND x.membership_id = ar.membership_id
                ORDER BY x.submitted_at DESC, x.id DESC LIMIT 1
            ) r ON TRUE
            WHERE ar.session_id = ? AND (?::bigint IS NULL OR ar.membership_id > ?)
            ORDER BY ar.membership_id
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> AdminAttendanceRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6)?.toInstant(), AttendancePresenceStatus.valueOf(rs.getString(7)), rs.getObject(8, Int::class.java), rs.getTimestamp(9)?.toInstant() != null, rs.getTimestamp(9)?.toInstant()) },
            generationId.value, sessionId, cursor, cursor, size + 1,
        )
        return AdminAttendanceList(rows.take(size), rows.drop(size).firstOrNull()?.membershipId)
    }

    override fun overrideStatus(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, status: AttendancePresenceStatus, reason: String?, earlyLeaveAt: Instant?, actor: StaffId) {
        requireSession(generationId, sessionId)
        jdbc.update("""
            UPDATE attendance_records SET presence_status = ?, staff_override_status = ?, staff_override_reason = ?, staff_override_by_staff_id = ?, staff_override_at = CURRENT_TIMESTAMP, early_leave_at = ? WHERE session_id = ? AND membership_id = ?
        """.trimIndent(), status.name, status.name, reason, actor.value, earlyLeaveAt?.let(Timestamp::from), sessionId, membershipId.value)
    }

    override fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId) {
        requireSession(generationId, sessionId)
        jdbc.update("""
            UPDATE attendance_records SET badge_verified_by_staff_id = ?, badge_verified_at = ? WHERE session_id = ? AND membership_id = ?
        """.trimIndent(), if (enabled) actor.value else null, if (enabled) Timestamp.from(Instant.now()) else null, sessionId, membershipId.value)
    }

    @Transactional
    override fun close(generationId: GenerationId, sessionId: Long, actor: StaffId) {
        requireSession(generationId, sessionId)
        jdbc.update("UPDATE sessions SET attendance_closed_at = CURRENT_TIMESTAMP WHERE id = ? AND attendance_closed_at IS NULL", sessionId)
        jdbc.update("UPDATE attendance_records SET presence_status = 'ABSENT', close_generated_at = CURRENT_TIMESTAMP WHERE session_id = ? AND presence_status = 'UNDECIDED'", sessionId)
        jdbc.update("""
            UPDATE attendance_records ar SET score_delta = CASE
                WHEN ar.presence_status = 'PRESENT' THEN 0
                WHEN ar.presence_status = 'LATE_ONE_HOUR' THEN CASE WHEN EXISTS (SELECT 1 FROM attendance_report_submissions r WHERE r.session_id = ar.session_id AND r.membership_id = ar.membership_id AND r.report_type = 'ONE_HOUR_LATE') THEN -4 ELSE -10 END
                WHEN ar.presence_status = 'LATE_THREE_HOUR' THEN CASE WHEN EXISTS (SELECT 1 FROM attendance_report_submissions r WHERE r.session_id = ar.session_id AND r.membership_id = ar.membership_id AND r.report_type = 'THREE_HOUR_LATE') THEN -8 ELSE -14 END
                WHEN ar.presence_status = 'EARLY_LEAVE' THEN CASE WHEN EXISTS (SELECT 1 FROM attendance_report_submissions r WHERE r.session_id = ar.session_id AND r.membership_id = ar.membership_id AND r.report_type = 'EARLY_LEAVE') THEN 0 ELSE -20 END
                WHEN ar.presence_status = 'EXCUSED_ABSENCE' THEN 0
                ELSE CASE WHEN EXISTS (SELECT 1 FROM attendance_report_submissions r WHERE r.session_id = ar.session_id AND r.membership_id = ar.membership_id AND r.report_type = 'ABSENT') THEN -12 ELSE -20 END
            END, score_calculated_at = CURRENT_TIMESTAMP WHERE ar.session_id = ?
        """.trimIndent(), sessionId)
    }

    @Transactional
    override fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId) {
        requireSession(generationId, sessionId)
        val reopened = jdbc.update("UPDATE sessions SET attendance_closed_at = NULL WHERE id = ? AND attendance_closed_at IS NOT NULL AND CURRENT_TIMESTAMP < (SELECT ends_at FROM sessions WHERE id = ?)", sessionId, sessionId)
        if (reopened == 1) {
            jdbc.update("UPDATE attendance_records SET presence_status = 'UNDECIDED', close_generated_at = NULL, score_delta = NULL, score_calculated_at = NULL WHERE session_id = ? AND close_generated_at IS NOT NULL", sessionId)
        }
    }

    private fun requireSession(generationId: GenerationId, sessionId: Long) {
        val exists = jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM sessions WHERE id = ? AND generation_id = ? AND deleted_at IS NULL)",
            Boolean::class.java,
            sessionId,
            generationId.value,
        ) ?: false
        if (!exists) throw AttendanceSessionNotFoundException(SessionId(sessionId))
    }
}
