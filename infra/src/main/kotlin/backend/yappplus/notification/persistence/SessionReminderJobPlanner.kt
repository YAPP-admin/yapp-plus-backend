package backend.yappplus.notification.persistence

import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.SessionReminderPolicy
import backend.yappplus.session.SessionType
import org.springframework.jdbc.core.JdbcTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant

/** Private collaborator of the existing dispatcher; all writes use its transaction. */
internal class SessionReminderJobPlanner(private val jdbc: JdbcTemplate) {
    fun reconcile(now: Instant) {
        jdbc.update("INSERT INTO session_reminder_dispatch_state(singleton,activated_at) VALUES (TRUE,?) ON CONFLICT DO NOTHING", Timestamp.from(now))
        val activation = jdbc.queryForObject("SELECT activated_at FROM session_reminder_dispatch_state WHERE singleton=TRUE FOR UPDATE", Timestamp::class.java)!!.toInstant()
        val sessions = jdbc.query("""SELECT id,session_type,starts_at,ends_at,name,location_name FROM sessions
            WHERE deleted_at IS NULL AND attendance_closed_at IS NULL AND ends_at>? ORDER BY id""",
            { rs, _ -> CalendarSession(rs.getLong(1), SessionType.valueOf(rs.getString(2)), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getString(5), rs.getString(6)) }, Timestamp.from(now))
        val valid = mutableSetOf<Pair<Long, String>>()
        sessions.forEach { session ->
            SessionReminderPolicy.plans(session.type, session.start, session.end).forEach planLoop@ { plan ->
                if (plan.dueAt < activation || plan.validUntil <= now) return@planLoop
                valid += session.id to plan.kind.name
                val key = "session:${session.id}:${plan.kind}"
                val fingerprint = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
                val push = SessionReminderPolicy.pushContent(plan.kind, session.start, session.name, session.location)
                val ids = jdbc.query("""INSERT INTO notification_jobs(source,session_id,reminder_kind,staff_id,idempotency_key,
                    request_fingerprint,content,target_role,status,scheduled_at,valid_until,session_starts_at,session_ends_at,created_at,push_title,push_body,navigation_target)
                    VALUES ('SESSION_REMINDER',?,?,NULL,?,?,?,'PLAYER','SCHEDULED',?,?,?,?,?,?,?,?)
                    ON CONFLICT(session_id,reminder_kind) WHERE source='SESSION_REMINDER' DO UPDATE SET
                        content=EXCLUDED.content,scheduled_at=EXCLUDED.scheduled_at,valid_until=EXCLUDED.valid_until,
                        session_starts_at=EXCLUDED.session_starts_at,session_ends_at=EXCLUDED.session_ends_at,
                        push_title=CASE WHEN (notification_jobs.scheduled_at,notification_jobs.valid_until,notification_jobs.session_starts_at,notification_jobs.session_ends_at) IS DISTINCT FROM (EXCLUDED.scheduled_at,EXCLUDED.valid_until,EXCLUDED.session_starts_at,EXCLUDED.session_ends_at) THEN EXCLUDED.push_title ELSE notification_jobs.push_title END,
                        push_body=CASE WHEN (notification_jobs.scheduled_at,notification_jobs.valid_until,notification_jobs.session_starts_at,notification_jobs.session_ends_at) IS DISTINCT FROM (EXCLUDED.scheduled_at,EXCLUDED.valid_until,EXCLUDED.session_starts_at,EXCLUDED.session_ends_at) THEN EXCLUDED.push_body ELSE notification_jobs.push_body END,
                        navigation_target=CASE WHEN (notification_jobs.scheduled_at,notification_jobs.valid_until,notification_jobs.session_starts_at,notification_jobs.session_ends_at) IS DISTINCT FROM (EXCLUDED.scheduled_at,EXCLUDED.valid_until,EXCLUDED.session_starts_at,EXCLUDED.session_ends_at) THEN EXCLUDED.navigation_target ELSE notification_jobs.navigation_target END,
                        status='SCHEDULED',finalized_at=NULL
                    WHERE ${NotificationJobSupport.sql()} AND notification_jobs.recipients_resolved_at IS NULL
                      AND notification_jobs.status IN ('SCHEDULED','QUEUED','CANCELED')
                      AND (notification_jobs.status<>'CANCELED' OR EXCLUDED.scheduled_at>?)
                      AND (notification_jobs.content,notification_jobs.scheduled_at,notification_jobs.valid_until,
                           notification_jobs.session_starts_at,notification_jobs.session_ends_at,notification_jobs.status)
                          IS DISTINCT FROM (EXCLUDED.content,EXCLUDED.scheduled_at,EXCLUDED.valid_until,
                           EXCLUDED.session_starts_at,EXCLUDED.session_ends_at,'SCHEDULED')
                    RETURNING id""", { rs, _ -> rs.getLong(1) }, session.id, plan.kind.name, key, fingerprint, plan.content,
                    Timestamp.from(plan.dueAt), Timestamp.from(plan.validUntil), Timestamp.from(session.start), Timestamp.from(session.end), Timestamp.from(now), push.title, push.body, push.navigationTarget, Timestamp.from(now))
                ids.forEach { history(it, "SCHEDULED", now) }
            }
        }
        // These jobs have no recipient/delivery rows yet, so locking them cannot invert delivery->job claim locks.
        val pending = jdbc.query("""SELECT id,session_id,reminder_kind FROM notification_jobs
            WHERE ${NotificationJobSupport.sql()} AND source='SESSION_REMINDER' AND recipients_resolved_at IS NULL AND status IN ('SCHEDULED','QUEUED')
            ORDER BY id FOR UPDATE""", { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getString(3)) })
        pending.filter { (it.second to it.third) !in valid }.forEach { (id, _, _) ->
            jdbc.update("UPDATE notification_jobs SET status='CANCELED',finalized_at=?,failure_reason='REMINDER_UNAVAILABLE' WHERE id=?", Timestamp.from(now), id)
            history(id, "CANCELED", now)
        }
    }

    fun isCurrent(jobId: Long, now: Instant): Boolean = jdbc.query(
        "SELECT j.id FROM notification_jobs j JOIN sessions s ON s.id=j.session_id WHERE j.id=? AND $CURRENT",
        { rs, _ -> rs.getLong(1) }, jobId, Timestamp.from(now), Timestamp.from(now)).isNotEmpty()

    fun eligibleUsers(jobId: Long, now: Instant, userId: Long? = null): List<Long> {
        val args = mutableListOf<Any>(jobId, Timestamp.from(now), Timestamp.from(now))
        val userFilter = if (userId == null) "" else "AND m.user_id=?".also { args += userId }
        return jdbc.query("""SELECT DISTINCT m.user_id FROM notification_jobs j
            JOIN sessions s ON s.id=j.session_id
            JOIN memberships m ON m.generation_id=s.generation_id AND m.status='PLAYER'
            JOIN users u ON u.id=m.user_id AND u.deleted_at IS NULL
            JOIN members account ON account.user_id=u.id AND account.review_status='APPROVED'
            WHERE j.id=? AND $CURRENT $userFilter
              AND (j.reminder_kind='DAY_BEFORE_REGULAR' OR (
                NOT EXISTS (SELECT 1 FROM active_attendance_report_submissions report
                    WHERE report.session_id=s.id AND report.membership_id=m.id AND report.report_type='ABSENT')
                AND NOT EXISTS (SELECT 1 FROM attendance_records ar WHERE ar.session_id=s.id AND ar.membership_id=m.id
                    AND (ar.checked_in_at IS NOT NULL OR (ar.staff_override_status IS NOT NULL AND ar.staff_override_status<>'UNDECIDED')))
                AND (s.session_type<>'TEAM' OR (
                    EXISTS (SELECT 1 FROM teams t WHERE t.id=m.team_id AND t.generation_id=s.generation_id AND t.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM team_attendance_photos p
                        JOIN team_attendance_photo_members pm ON pm.photo_id=p.id
                        WHERE p.session_id=s.id AND p.generation_id=s.generation_id AND p.status='PENDING'
                          AND pm.membership_id=m.id AND pm.selected
                          AND NOT EXISTS (SELECT 1 FROM team_attendance_photos newer
                              WHERE newer.session_id=p.session_id AND newer.team_id=p.team_id AND newer.status<>'REPLACED'
                                AND (newer.submitted_at,newer.id)>(p.submitted_at,p.id)))
                    AND (SELECT p.status FROM team_attendance_photos p
                        WHERE p.session_id=s.id AND p.team_id=m.team_id AND p.status<>'REPLACED'
                        ORDER BY p.submitted_at DESC,p.id DESC LIMIT 1) IS DISTINCT FROM 'APPROVED'
                ))
              )) ORDER BY m.user_id""", { rs, _ -> rs.getLong(1) }, *args.toTypedArray())
    }

    private fun history(jobId: Long, status: String, now: Instant) {
        jdbc.update("INSERT INTO notification_status_history(job_id,status,changed_at) VALUES (?,?,?)", jobId, status, Timestamp.from(now))
    }
    private data class CalendarSession(val id: Long, val type: SessionType, val start: Instant, val end: Instant, val name: String, val location: String?)
    private companion object {
        val CURRENT = """${NotificationJobSupport.sql("j")} AND j.source='SESSION_REMINDER' AND s.deleted_at IS NULL AND s.attendance_closed_at IS NULL
            AND s.starts_at=j.session_starts_at AND s.ends_at=j.session_ends_at
            AND j.scheduled_at<=? AND j.valid_until>?
            AND (j.reminder_kind='BEFORE_ATTENDANCE_END' OR s.session_type='REGULAR')""".trimIndent()
    }
}
