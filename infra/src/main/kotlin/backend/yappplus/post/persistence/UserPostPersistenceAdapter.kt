package backend.yappplus.post.persistence

import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.post.application.UserPostAssignmentRecord
import backend.yappplus.post.application.UserPostCursor
import backend.yappplus.post.application.UserPostDetailRecord
import backend.yappplus.post.application.UserPostImageRecord
import backend.yappplus.post.application.UserPostListItem
import backend.yappplus.post.application.UserPostPage
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.LocalDate
import java.util.LinkedHashMap
import java.util.LinkedHashSet

@Repository
internal class UserPostPersistenceAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) : UserPostAccessPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun <T : Any> withActiveUser(userId: Long, block: () -> T): T = requireNotNull(transactions.execute {
        val active = jdbc.query(
            "SELECT deleted_at FROM users WHERE id = ? FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1) == null }, userId,
        ).singleOrNull() == true
        if (!active) throw backend.yappplus.post.application.UserPostNotFoundException()
        block()
    })

    override fun findVisibleDetail(userId: Long, postId: Long): UserPostDetailRecord? {
        val sql = """WITH viewer AS (SELECT ?::bigint AS user_id),
            authorized_post AS MATERIALIZED (
                SELECT p.id, p.category_code, p.title, p.content_markdown, p.created_at, p.audience_kind, p.audience_group, p.deleted_at
                FROM posts p CROSS JOIN viewer v
                WHERE p.id = ? AND ${PostAccessSql.visible("p", "v.user_id")}
            ), read_stats AS (
                SELECT p.id AS post_id, COUNT(ack.user_id) AS read_count
                FROM authorized_post p LEFT JOIN post_acknowledgements ack
                    ON ack.post_id = p.id AND ${PostAccessSql.visible("p", "ack.user_id")}
                GROUP BY p.id
            )
            SELECT p.id, p.category_code, p.title, p.content_markdown, p.created_at,
                   a.deadline_date, a.submission_url, a.submission_link_text,
                   pos.position, img.storage_key, img.original_filename, img.content_type,
                   img.size_bytes, img.display_order, stats.read_count,
                   EXISTS (SELECT 1 FROM post_acknowledgements mine CROSS JOIN viewer v
                           WHERE mine.post_id = p.id AND mine.user_id = v.user_id) AS self_read
            FROM authorized_post p
            JOIN read_stats stats ON stats.post_id = p.id
            LEFT JOIN assignment_post_details a ON a.post_id = p.id
            LEFT JOIN post_audience_positions pos ON pos.post_id = p.id
            LEFT JOIN post_images img ON img.post_id = p.id
            ORDER BY pos.position, img.display_order""".trimIndent()
        val positions = LinkedHashSet<String>()
        val images = LinkedHashMap<String, UserPostImageRecord>()
        var detail: UserPostDetailRecord? = null
        jdbc.query(sql, { rs ->
            rs.getString("position")?.let(positions::add)
            rs.getString("storage_key")?.let { key ->
                images.putIfAbsent(key, UserPostImageRecord(key, rs.getString("original_filename"),
                    rs.getString("content_type"), rs.getLong("size_bytes"), rs.getInt("display_order")))
            }
            if (detail == null) {
                val deadline = rs.getObject("deadline_date", LocalDate::class.java)
                detail = UserPostDetailRecord(
                    rs.getLong("id"), PostCategoryCode(rs.getString("category_code")), rs.getString("title"),
                    rs.getString("content_markdown"), rs.getTimestamp("created_at").toInstant(),
                    deadline?.let { UserPostAssignmentRecord(it, positions.toList(), rs.getString("submission_url"), rs.getString("submission_link_text")) },
                    emptyList(), rs.getLong("read_count"), rs.getBoolean("self_read"),
                )
            }
        }, userId, postId)
        return detail?.copy(
            assignment = detail.assignment?.copy(positions = positions.toList()),
            images = images.values.sortedBy { it.displayOrder },
        )
    }

    override fun canRead(userId: Long, postId: Long): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM posts p WHERE p.id = ? AND ${PostAccessSql.visible("p", "?")})",
        Boolean::class.java, postId, userId, userId, userId, userId, userId,
    ) ?: false

    override fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int): UserPostPage {
        val filter = if (type == null) "" else "AND p.category_code = ?"
        val cursorFilter = if (cursor == null) "" else "AND (p.published_at, p.id) < (?, ?)"
        val args = mutableListOf<Any>(userId, userId, userId, userId, userId)
        type?.let { args += it.value }
        cursor?.let { args += Timestamp.from(it.publishedAt); args += it.postId }
        args += size
        val sql = """WITH eligible AS MATERIALIZED (
                SELECT p.id, p.category_code, p.title, p.created_at, p.published_at, a.deadline_date
                FROM posts p LEFT JOIN assignment_post_details a ON a.post_id = p.id
                WHERE ${PostAccessSql.visible("p", "?")} $filter
            ), totals AS (SELECT COUNT(*) AS total_count FROM eligible),
            page AS (SELECT * FROM eligible p WHERE TRUE $cursorFilter ORDER BY p.published_at DESC, p.id DESC LIMIT ?)
            SELECT totals.total_count, page.* FROM totals LEFT JOIN page ON TRUE
            ORDER BY page.published_at DESC NULLS LAST, page.id DESC NULLS LAST""".trimIndent()
        var total = 0L
        val items = jdbc.query(sql, { rs, _ ->
            total = rs.getLong("total_count")
            val id = rs.getObject("id") ?: return@query null
            UserPostListItem(
                (id as Number).toLong(), PostCategoryCode(rs.getString("category_code")), rs.getString("title"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("published_at").toInstant(),
                rs.getObject("deadline_date", LocalDate::class.java),
            )
        }, *args.toTypedArray()).filterNotNull()
        return UserPostPage(items, total)
    }
}
