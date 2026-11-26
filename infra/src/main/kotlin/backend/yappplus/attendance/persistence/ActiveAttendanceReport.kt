package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportType
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant

internal data class ActiveAttendanceReportItem(
    val reportId: Long,
    val type: AttendanceReportType,
    val reason: String?,
    val submittedAt: Instant,
    val legacy: Boolean,
)

/** Legacy clients saw the latest individual submission before bundled reports existed. */
internal fun JdbcTemplate.findActiveAttendanceReport(
    generationId: Long,
    sessionId: Long,
    membershipId: Long,
): List<ActiveAttendanceReportItem> = query(
    """
    WITH scoped AS MATERIALIZED (
        SELECT id, bundle_id, bundle_revision_id, report_type, reason, submitted_at
        FROM active_attendance_report_submissions
        WHERE generation_id = ? AND session_id = ? AND membership_id = ?
    ), latest AS (
        SELECT id, bundle_revision_id FROM scoped ORDER BY submitted_at DESC, id DESC LIMIT 1
    )
    SELECT COALESCE(r.bundle_id, r.id) AS report_id, r.report_type, r.reason, r.submitted_at, r.bundle_id IS NULL AS legacy
    FROM scoped r CROSS JOIN latest l
    WHERE r.id = l.id OR r.bundle_revision_id = l.bundle_revision_id
    ORDER BY r.submitted_at DESC, r.id DESC
    """.trimIndent(),
    { rs, _ ->
        val type = when (val raw = rs.getString("report_type")) {
            "ONE_HOUR_LATE", "THREE_HOUR_LATE" -> AttendanceReportType.LATE
            else -> AttendanceReportType.valueOf(raw)
        }
        ActiveAttendanceReportItem(
            rs.getLong("report_id"), type, rs.getString("reason"),
            rs.getTimestamp("submitted_at").toInstant(), rs.getBoolean("legacy"),
        )
    }, generationId, sessionId, membershipId,
)
