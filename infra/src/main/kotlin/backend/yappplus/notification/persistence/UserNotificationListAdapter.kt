package backend.yappplus.notification.persistence

import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.notification.application.UserNotificationAnchor
import backend.yappplus.notification.application.UserNotificationListPort
import backend.yappplus.notification.application.UserNotificationRow
import backend.yappplus.notification.application.NotificationNavigationTarget
import backend.yappplus.notification.application.UserNotificationType
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp

@Repository
class UserNotificationListAdapter(private val jdbc: JdbcTemplate) : UserNotificationListPort {
    override fun find(userId: Long, anchor: UserNotificationAnchor?, limit: Int): List<UserNotificationRow> = try {
        val cursorPredicate = if (anchor == null) "" else "AND (r.created_at,r.id) < (?,?)"
        val args = mutableListOf<Any>(userId)
        anchor?.let { args.add(Timestamp.from(it.createdAt)); args.add(it.recipientId) }
        args.add(limit)
        jdbc.query("""SELECT r.id,CASE WHEN r.post_id IS NULL THEN j.content ELSE r.content_at_create END AS content,
            r.created_at,r.post_id,j.source,j.session_id,j.reminder_kind,j.settlement_id,settlement.afterparty_id,j.title,j.settlement_kind,j.impromptu_id, CASE WHEN r.post_id IS NOT NULL AND pj.push_heading_at_publish IS NOT NULL THEN 'POST_DETAIL' ELSE j.navigation_target END AS navigation_target FROM notification_recipients r
            LEFT JOIN notification_jobs j ON j.id=r.job_id
            LEFT JOIN post_push_jobs pj ON pj.post_id=r.post_id
            LEFT JOIN afterparty_settlements settlement ON settlement.id=j.settlement_id
            WHERE r.user_id=? AND ((r.post_id IS NOT NULL AND r.job_id IS NULL) OR (r.post_id IS NULL AND ${NotificationJobSupport.sql("j")})) $cursorPredicate
            ORDER BY r.created_at DESC,r.id DESC LIMIT ?""".trimIndent(),
            { rs, _ ->
                val postId = (rs.getObject("post_id") as? Number)?.toLong()
                UserNotificationRow(rs.getLong("id"), rs.getString("content"), rs.getTimestamp("created_at").toInstant(),
                    when {
                        postId != null -> UserNotificationType.POST
                        rs.getString("source") == "SESSION_REMINDER" -> UserNotificationType.SESSION_REMINDER
                        rs.getString("source") == "SETTLEMENT" -> UserNotificationType.SETTLEMENT
                        rs.getString("source") == "IMPROMPTU_SCHEDULE" -> UserNotificationType.IMPROMPTU_SCHEDULE
                        else -> UserNotificationType.GENERAL
                    }, postId, (rs.getObject("session_id") as? Number)?.toLong(), rs.getString("reminder_kind")?.let(SessionReminderKind::valueOf),
                    (rs.getObject("settlement_id") as? Number)?.toLong(),(rs.getObject("afterparty_id") as? Number)?.toLong(),rs.getString("title"),rs.getString("settlement_kind"),rs.getString("navigation_target")?.let(NotificationNavigationTarget::valueOf), rs.getObject("impromptu_id", Long::class.javaObjectType))
            },
            *args.toTypedArray())
    } catch (error: DataAccessException) { throw NotificationStorageException(error) }
}
