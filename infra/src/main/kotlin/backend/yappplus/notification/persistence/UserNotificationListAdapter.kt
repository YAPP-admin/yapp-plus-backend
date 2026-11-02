package backend.yappplus.notification.persistence

import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.notification.application.UserNotificationAnchor
import backend.yappplus.notification.application.UserNotificationListPort
import backend.yappplus.notification.application.UserNotificationRow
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
            r.created_at,r.post_id FROM notification_recipients r
            LEFT JOIN notification_jobs j ON j.id=r.job_id
            WHERE r.user_id=? $cursorPredicate
            ORDER BY r.created_at DESC,r.id DESC LIMIT ?""".trimIndent(),
            { rs, _ ->
                val postId = (rs.getObject("post_id") as? Number)?.toLong()
                UserNotificationRow(rs.getLong("id"), rs.getString("content"), rs.getTimestamp("created_at").toInstant(),
                    if (postId == null) UserNotificationType.GENERAL else UserNotificationType.POST, postId)
            },
            *args.toTypedArray())
    } catch (error: DataAccessException) { throw NotificationStorageException(error) }
}
