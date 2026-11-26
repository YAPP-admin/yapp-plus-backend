package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportSelection
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant

@Component
internal class PostgresAttendanceReportBundleWriter(
    private val jdbc: JdbcTemplate,
    private val events: PostgresAttendanceEventAdapter,
) {
    // The caller holds the session lock and owns the transaction for the revision.
    fun append(
        generationId: Long,
        sessionId: Long,
        membershipId: Long,
        selection: AttendanceReportSelection,
        submittedAt: Instant,
        stableBundleId: Long? = null,
    ): Long {
        val revisionId = requireNotNull(
            jdbc.queryForObject(
                "SELECT nextval(pg_get_serial_sequence('attendance_report_submissions', 'id'))",
                Long::class.java,
            ),
        )
        val reportId = stableBundleId ?: revisionId
        selection.types.forEachIndexed { index, type ->
            val submissionId = requireNotNull(jdbc.queryForObject(
                """
                INSERT INTO attendance_report_submissions(
                    id, generation_id, session_id, membership_id, report_type, reason, submitted_at, bundle_id, bundle_revision_id
                )
                VALUES (COALESCE(?::bigint, nextval(pg_get_serial_sequence('attendance_report_submissions', 'id'))),
                        ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """.trimIndent(), Long::class.java,
                revisionId.takeIf { index == 0 }, generationId, sessionId, membershipId,
                type.name, selection.reason.value, Timestamp.from(submittedAt), reportId, revisionId,
            ))
            events.reportSubmitted(submissionId)
        }
        return reportId
    }
}
