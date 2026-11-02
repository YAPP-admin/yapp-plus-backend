package backend.yappplus.notification.persistence

import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.notification.application.UserNotificationAnchor
import backend.yappplus.notification.application.UserNotificationListPort
import backend.yappplus.notification.application.UserNotificationRow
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
        jdbc.query("""SELECT r.id,j.content,r.created_at FROM notification_recipients r
            JOIN notification_jobs j ON j.id=r.job_id
            WHERE r.user_id=? $cursorPredicate
            ORDER BY r.created_at DESC,r.id DESC LIMIT ?""".trimIndent(),
            { rs, _ -> UserNotificationRow(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()) },
            *args.toTypedArray())
    } catch (error: DataAccessException) { throw NotificationStorageException(error) }
}
