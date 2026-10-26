package backend.yappplus.post.persistence

import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.post.application.UserPostCursor
import backend.yappplus.post.application.UserPostListItem
import backend.yappplus.post.application.UserPostPage
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.LocalDate

@Repository
internal class UserPostPersistenceAdapter(private val jdbc: JdbcTemplate) : UserPostAccessPort {
    override fun canRead(userId: Long, postId: Long): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM posts p WHERE p.id = ? AND ${PostAccessSql.visible("p", "?")})",
        Boolean::class.java, postId, userId, userId, userId, userId,
    ) ?: false

    override fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int): UserPostPage {
        val filter = if (type == null) "" else "AND p.category_code = ?"
        val cursorFilter = if (cursor == null) "" else "AND (p.published_at, p.id) < (?, ?)"
        val args = mutableListOf<Any>(userId, userId, userId, userId)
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
