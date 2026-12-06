package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportTimes
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AttendanceHistoryAnchor
import backend.yappplus.attendance.application.AttendanceHistoryQueryPort
import backend.yappplus.attendance.application.AttendanceHistoryQueryResult
import backend.yappplus.attendance.application.AttendanceHistoryRow
import backend.yappplus.attendance.application.AttendanceHistorySummary
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.InvalidAttendanceHistoryCursorException
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId

@Repository
internal class PostgresAttendanceHistoryQueryAdapter(private val jdbc: JdbcTemplate) : AttendanceHistoryQueryPort {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun find(userId: UserId, now: Instant, anchor: AttendanceHistoryAnchor?, limit: Int): AttendanceHistoryQueryResult =
        try {
            findInSnapshot(userId, now, anchor, limit)
        } catch (exception: DataAccessException) {
            throw AttendancePersistenceException(exception)
        }

    private fun findInSnapshot(userId: UserId, now: Instant, anchor: AttendanceHistoryAnchor?, limit: Int): AttendanceHistoryQueryResult {
        val today = now.atZone(SEOUL).toLocalDate()
        val generations = jdbc.query(
            "SELECT id FROM generations WHERE activity_started_at <= ? AND activity_ended_at >= ? ORDER BY id",
            { rs, _ -> rs.getLong(1) }, today, today,
        )
        if (generations.size > 1) throw ActiveGenerationConflictException()
        val generationId = generations.singleOrNull() ?: return emptyResult(anchor)
        val membershipId = jdbc.query(
            "SELECT id FROM memberships WHERE user_id = ? AND generation_id = ? AND status = 'PLAYER'",
            { rs, _ -> rs.getLong(1) }, userId.value, generationId,
        ).singleOrNull() ?: return emptyResult(anchor)
        if (anchor != null) {
            if (anchor.userId != userId.value || anchor.generationId != generationId) throw InvalidAttendanceHistoryCursorException()
            val validAnchor = jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM sessions WHERE id = ? AND generation_id = ? AND starts_at = ? AND starts_at <= ? AND deleted_at IS NULL)",
                Boolean::class.java, anchor.sessionId, generationId, Timestamp.from(anchor.startsAt), Timestamp.from(now),
            ) == true
            if (!validAnchor) throw InvalidAttendanceHistoryCursorException()
        }
        val summary = jdbc.queryForObject(
            "SELECT COUNT(*)::int AS total, COUNT(*) FILTER (WHERE starts_at <= ?)::int AS started FROM sessions WHERE generation_id = ? AND deleted_at IS NULL",
            { rs, _ -> AttendanceHistorySummary(rs.getInt(1), rs.getInt(2)) }, Timestamp.from(now), generationId,
        )
        val keyset = if (anchor == null) "" else "AND (s.starts_at, s.id) < (?, ?)"
        val params = mutableListOf<Any>(membershipId, membershipId, membershipId, generationId, Timestamp.from(now))
        if (anchor != null) {
            params += Timestamp.from(anchor.startsAt)
            params += anchor.sessionId
        }
        params += limit
        val rows = jdbc.query(
            """SELECT s.id, s.name, s.session_type, s.starts_at, s.ends_at, s.attendance_closed_at,
                      ar.presence_status, ar.staff_override_status, ar.staff_override_policy_version, ar.staff_selected_statuses, ar.staff_override_at, ar.normal_present_from_team_photo, ar.checked_in_at, ar.early_leave_at,
                      photo.status AS photo_status, photo.selected AS photo_selected,
                      reports.late_at, reports.early_at, reports.absent_at
               FROM sessions s
               LEFT JOIN attendance_records ar ON ar.session_id = s.id AND ar.membership_id = ?
               LEFT JOIN LATERAL (
                   SELECT p.status, pm.selected FROM team_attendance_photo_members pm
                   JOIN team_attendance_photos p ON p.id = pm.photo_id
                   WHERE pm.membership_id = ? AND p.session_id = s.id AND p.status <> 'REPLACED'
                   ORDER BY p.submitted_at DESC, p.id DESC LIMIT 1
               ) photo ON s.session_type = 'TEAM'
               LEFT JOIN LATERAL (
                   SELECT max(submitted_at) FILTER (WHERE report_type IN ('LATE', 'ONE_HOUR_LATE', 'THREE_HOUR_LATE')) AS late_at,
                          max(submitted_at) FILTER (WHERE report_type = 'EARLY_LEAVE') AS early_at,
                          max(submitted_at) FILTER (WHERE report_type = 'ABSENT') AS absent_at
                   FROM active_attendance_report_submissions
                   WHERE session_id = s.id AND membership_id = ?
               ) reports ON TRUE
               WHERE s.generation_id = ? AND s.deleted_at IS NULL AND s.starts_at <= ? $keyset
               ORDER BY s.starts_at DESC, s.id DESC LIMIT ?""",
            { rs, _ -> AttendanceHistoryRow(
                sessionId = rs.getLong("id"),
                sessionName = rs.getString("name"),
                sessionType = SessionType.valueOf(rs.getString("session_type")),
                startsAt = rs.getTimestamp("starts_at").toInstant(),
                endsAt = rs.getTimestamp("ends_at").toInstant(),
                closed = rs.getTimestamp("attendance_closed_at") != null,
                presenceStatus = rs.getString("presence_status")?.let(AttendancePresenceStatus::valueOf) ?: AttendancePresenceStatus.UNDECIDED,
                staffOverrideStatus = rs.getString("staff_override_status")?.let(AttendancePresenceStatus::valueOf),
                checkedInAt = rs.getTimestamp("checked_in_at")?.toInstant(),
                earlyLeaveAt = rs.getTimestamp("early_leave_at")?.toInstant(),
                photoStatus = rs.getString("photo_status"),
                photoSelected = rs.getObject("photo_selected") as? Boolean,
                staffOverridePolicyVersion = attendanceScorePolicyVersion((rs.getObject("staff_override_policy_version") as? Number)?.toInt()),
                explicitStaffOverride = rs.explicitStaffOverride(),
                normalPresentFromTeamPhoto = rs.getBoolean("normal_present_from_team_photo"),
                reports = AttendanceReportTimes(
                    rs.getTimestamp("late_at")?.toInstant(),
                    rs.getTimestamp("early_at")?.toInstant(),
                    rs.getTimestamp("absent_at")?.toInstant(),
                ),
            ) },
            *params.toTypedArray(),
        )
        return AttendanceHistoryQueryResult(generationId, summary, rows)
    }

    private fun emptyResult(anchor: AttendanceHistoryAnchor?): AttendanceHistoryQueryResult {
        if (anchor != null) throw InvalidAttendanceHistoryCursorException()
        return AttendanceHistoryQueryResult(null, AttendanceHistorySummary(0, 0), emptyList())
    }

    private companion object { val SEOUL: ZoneId = ZoneId.of("Asia/Seoul") }
}
