package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.gathering.application.AdminGatheringCertificationComment
import backend.yappplus.gathering.application.AdminGatheringCertificationDetailPort
import backend.yappplus.gathering.application.AdminGatheringCertificationPost
import backend.yappplus.gathering.application.AdminGatheringCertificationDetailSnapshot
import backend.yappplus.gathering.application.GatheringPersistenceException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.OffsetDateTime

@Repository
class PostgresAdminGatheringCertificationDetailAdapter(
    private val gatherings: PostgresGatheringAdapter,
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) : AdminGatheringCertificationDetailPort {
    private val reads = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    override fun read(gatheringId: Long, week: GatheringWeek, now: Instant): AdminGatheringCertificationDetailSnapshot? = try {
        reads.execute {
            val summary = gatherings.findAt(gatheringId, now) ?: return@execute null
            val post = representativePost(gatheringId, week)
            AdminGatheringCertificationDetailSnapshot(summary, post?.copy(comments = comments(post.id)))
        }
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }

    private fun representativePost(gatheringId: Long, week: GatheringWeek): AdminGatheringCertificationPost? =
        jdbc.query(
            """
            SELECT p.id, p.created_at, p.body, p.photo_references, $AUTHOR_NAME AS author_name,
                   (SELECT count(*) FROM gathering_activity_post_likes l WHERE l.post_id = p.id) AS like_count,
                   (SELECT count(*) FROM gathering_activity_post_comments c
                    WHERE c.post_id = p.id AND c.deleted_at IS NULL) AS comment_count
            FROM (
                SELECT id, author_user_id, created_at, body, photo_references
                FROM gathering_activity_posts
                WHERE gathering_id = ? AND activity_week = ? AND deleted_at IS NULL
                ORDER BY created_at ASC, id ASC
                LIMIT 1
            ) p
            JOIN users author ON author.id = p.author_user_id
            """.trimIndent(),
            { rs, _ ->
                val photos = rs.getArray("photo_references")
                val references = try {
                    (photos.array as Array<*>).map { it as String }
                } finally {
                    photos.free()
                }
                AdminGatheringCertificationPost(
                    id = rs.getLong("id"),
                    authorName = rs.getString("author_name"),
                    createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                    body = rs.getString("body"),
                    photoReferences = references,
                    likeCount = rs.getLong("like_count"),
                    commentCount = rs.getLong("comment_count"),
                    comments = emptyList(),
                )
            },
            gatheringId, week.number,
        ).singleOrNull()

    private fun comments(postId: Long): List<AdminGatheringCertificationComment> = jdbc.query(
        """
        SELECT c.id, c.body, $AUTHOR_NAME AS author_name
        FROM gathering_activity_post_comments c
        JOIN users author ON author.id = c.author_user_id
        WHERE c.post_id = ? AND c.deleted_at IS NULL
        ORDER BY c.created_at DESC, c.id DESC
        LIMIT ?
        """.trimIndent(),
        { rs, _ -> AdminGatheringCertificationComment(rs.getLong("id"), rs.getString("author_name"), rs.getString("body")) },
        postId, AdminGatheringCertificationPost.COMMENT_LIMIT,
    )

    private companion object {
        val AUTHOR_NAME = """
            CASE WHEN author.deleted_at IS NOT NULL OR (
                EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = author.id)
                AND NOT EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = author.id AND m.status <> 'WITHDRAWN')
            ) THEN '탈퇴 사용자' ELSE author.name END
        """.trimIndent()
    }
}
