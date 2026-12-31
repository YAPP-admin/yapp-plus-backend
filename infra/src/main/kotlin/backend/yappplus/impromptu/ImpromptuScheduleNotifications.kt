package backend.yappplus.impromptu

import backend.yappplus.notification.application.NotificationPushPolicy
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Component
internal class ImpromptuScheduleNotifications(private val jdbc: JdbcTemplate) {
    fun enqueue(id: Long, draft: ImpromptuDraft, at: Instant) {
        val payload = NotificationPushPolicy.impromptuSchedule(draft.title, draft.startsDate, draft.startsTime)
        val event = UUID.randomUUID().toString()
        val now = Timestamp.from(at)
        jdbc.update(
            """
            WITH eligible AS (
                SELECT p.user_id FROM impromptu_participants p
                JOIN users u ON u.id = p.user_id AND u.deleted_at IS NULL
                JOIN members m ON m.user_id = p.user_id AND m.review_status = 'APPROVED'
                WHERE p.impromptu_id = ? AND p.cancelled_at IS NULL
            ), job AS (
                INSERT INTO notification_jobs(
                    source, impromptu_id, idempotency_key, request_fingerprint, title, content,
                    target_role, status, created_at, push_title, push_body, navigation_target
                )
                SELECT 'IMPROMPTU_SCHEDULE', ?, ?, ?, ?, ?, 'ALL_USERS', 'QUEUED', ?, ?, ?, ?
                WHERE EXISTS (SELECT 1 FROM eligible)
                RETURNING id
            ), recipients AS (
                INSERT INTO notification_recipients(job_id, user_id, created_at)
                SELECT job.id, eligible.user_id, ? FROM job CROSS JOIN eligible
            )
            INSERT INTO notification_status_history(job_id, status, changed_at)
            SELECT id, 'QUEUED', ? FROM job
            """.trimIndent(),
            id, id, "impromptu:$event", event, payload.title, payload.body, now, payload.title, payload.body,
            payload.navigationTarget.name, now, now,
        )
    }
}
