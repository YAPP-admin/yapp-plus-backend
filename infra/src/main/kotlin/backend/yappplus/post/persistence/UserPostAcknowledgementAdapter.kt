package backend.yappplus.post.persistence

import backend.yappplus.post.application.UserPostAcknowledgementFailedException
import backend.yappplus.post.application.UserPostAcknowledgementPort
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class UserPostAcknowledgementAdapter(private val jdbc: JdbcTemplate) : UserPostAcknowledgementPort {
    override fun acknowledge(userId: Long, postId: Long): Boolean {
        val sql = """WITH viewer AS (SELECT ?::bigint AS user_id),
            authorized AS MATERIALIZED (
                SELECT p.id FROM posts p CROSS JOIN viewer v
                WHERE p.id = ? AND ${PostAccessSql.visible("p", "v.user_id")}
            ), inserted AS (
                INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at)
                SELECT a.id, v.user_id, statement_timestamp()
                FROM authorized a CROSS JOIN viewer v
                ON CONFLICT (post_id, user_id) DO NOTHING
                RETURNING post_id
            )
            SELECT EXISTS (SELECT 1 FROM authorized) AS authorized,
                   EXISTS (SELECT 1 FROM inserted) AS inserted""".trimIndent()
        return try {
            jdbc.queryForObject(sql, { rs, _ -> rs.getBoolean("authorized") }, userId, postId)
        } catch (exception: DataAccessException) {
            throw UserPostAcknowledgementFailedException(exception)
        }
    }
}
