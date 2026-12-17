package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringCommentBody
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.EditedGatheringComment
import backend.yappplus.gathering.application.GatheringCommentAuthorRequiredException
import backend.yappplus.gathering.application.GatheringCommentEditClosedException
import backend.yappplus.gathering.application.GatheringCommentEditPort
import backend.yappplus.gathering.application.GatheringCommentNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
internal class PostgresGatheringCommentEditAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val gatherings: GatheringQueryPort,
    private val clock: Clock,
) : GatheringCommentEditPort {
    private val writes = TransactionTemplate(transactionManager)

    override fun edit(
        requester: UserId,
        gatheringId: Long,
        postId: Long,
        commentId: Long,
        body: GatheringCommentBody,
    ): EditedGatheringComment = try {
        checkNotNull(writes.execute {
            // Lock parents before the comment so ending a gathering or deleting a parent serializes with edits.
            jdbc.query(
                "SELECT id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                { rs, _ -> rs.getLong("id") }, gatheringId,
            ).singleOrNull() ?: throw GatheringCommentNotFoundException()
            val week = jdbc.query(
                """
                SELECT activity_week FROM gathering_activity_posts
                WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL FOR UPDATE
                """.trimIndent(),
                { rs, _ -> rs.getInt("activity_week") }, postId, gatheringId,
            ).singleOrNull() ?: throw GatheringCommentNotFoundException()
            val authorId = jdbc.query(
                """
                SELECT author_user_id FROM gathering_activity_post_comments
                WHERE id = ? AND post_id = ? AND deleted_at IS NULL FOR UPDATE
                """.trimIndent(),
                { rs, _ -> rs.getLong("author_user_id") }, commentId, postId,
            ).singleOrNull() ?: throw GatheringCommentNotFoundException()

            val summary = gatherings.find(gatheringId) ?: throw GatheringCommentNotFoundException()
            if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) {
                throw GatheringCommentEditClosedException()
            }
            val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
            val state = summary.gathering.stateAt(now, hasMemberAtClose = true)
            if (state == GatheringState.RECRUITING) throw GatheringCommentEditClosedException()
            if (week > summary.gathering.lastActivityWeekAt(now).number) throw GatheringCommentNotFoundException()
            if (authorId != requester.value) throw GatheringCommentAuthorRequiredException()
            if (state == GatheringState.ENDED) throw GatheringCommentEditClosedException()

            jdbc.query(
                """
                UPDATE gathering_activity_post_comments
                SET body = ?, edited_at = greatest(?, created_at, edited_at)
                WHERE id = ?
                RETURNING id, body, created_at, edited_at
                """.trimIndent(),
                { rs, _ ->
                    EditedGatheringComment(
                        id = rs.getLong("id"),
                        body = rs.getString("body"),
                        createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                        editedAt = rs.getObject("edited_at", OffsetDateTime::class.java).toInstant(),
                    )
                }, body.value, now.atOffset(ZoneOffset.UTC), commentId,
            ).single()
        })
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }
}
