package backend.yappplus.notification.persistence

import backend.yappplus.notification.NotificationStatus
import backend.yappplus.notification.NotificationTargetRole
import backend.yappplus.notification.application.NotificationHistoryCursor
import backend.yappplus.notification.application.NotificationHistoryReadPort
import backend.yappplus.notification.application.NotificationHistoryRow
import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp

@Repository
class NotificationHistoryPersistenceAdapter(private val jdbc: JdbcTemplate) : NotificationHistoryReadPort {
    override fun findPage(cursor: NotificationHistoryCursor?, limit: Int): List<NotificationHistoryRow> = try {
        require(limit in 1..100)
        val args = mutableListOf<Any>()
        if (cursor != null) {
            args += Timestamp.from(cursor.referenceAt)
            args += cursor.id
        }
        args += limit
        jdbc.query(
            notificationHistoryPageSql(cursor != null),
            { rs, _ ->
                NotificationHistoryRow(
                    id = rs.getLong("id"),
                    content = rs.getString("content"),
                    targetRole = NotificationTargetRole.valueOf(rs.getString("target_role")),
                    targetPosition = rs.getString("target_position")?.let(Position::valueOf),
                    internalStatus = NotificationStatus.valueOf(rs.getString("status")),
                    referenceAt = checkNotNull(rs.getTimestamp("reference_at")) { "Notification history reference time is missing." }.toInstant(),
                )
            },
            *args.toTypedArray(),
        )
    } catch (error: DataAccessException) {
        throw NotificationStorageException(error)
    } catch (error: IllegalArgumentException) {
        throw NotificationStorageException(error)
    }
}

internal fun notificationHistoryPageSql(hasCursor: Boolean): String {
    val filter = if (hasCursor) "WHERE (reference_at, id) < (?::timestamptz, ?::bigint)" else ""
    return """
        WITH current_rows AS (
            SELECT j.id, j.content, j.target_role, j.target_position, j.status,
                CASE
                    WHEN j.status = 'SCHEDULED' THEN j.scheduled_at
                    WHEN j.status IN ('QUEUED','SENDING','RETRY_PENDING')
                        THEN COALESCE(attempts.last_result_at, j.scheduled_at, j.created_at)
                    WHEN j.status IN ('COMPLETED','PARTIALLY_FAILED') THEN attempts.last_result_at
                    WHEN j.status = 'FAILED' THEN COALESCE(attempts.last_result_at, j.finalized_at)
                    ELSE j.finalized_at
                END AS reference_at
            FROM notification_jobs j
            LEFT JOIN (
                SELECT d.job_id, MAX(a.result_at) AS last_result_at
                FROM notification_deliveries d
                JOIN notification_delivery_attempts a ON a.delivery_id = d.id
                JOIN notification_jobs scoped_job ON scoped_job.id = d.job_id AND scoped_job.source = 'GENERAL'
                GROUP BY d.job_id
            ) attempts ON attempts.job_id = j.id
            WHERE j.source='GENERAL'
        )
        SELECT id, content, target_role, target_position, status, reference_at
        FROM current_rows
        $filter
        ORDER BY reference_at DESC, id DESC
        LIMIT ?
    """.trimIndent()
}
