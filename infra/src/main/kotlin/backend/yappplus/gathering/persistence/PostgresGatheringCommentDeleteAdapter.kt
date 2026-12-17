package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.GatheringCommentDeleteClosedException
import backend.yappplus.gathering.application.GatheringCommentDeleteForbiddenException
import backend.yappplus.gathering.application.GatheringCommentDeletePort
import backend.yappplus.gathering.application.GatheringCommentDeleteTargetNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalRequiredException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.ZoneOffset

@Repository
internal class PostgresGatheringCommentDeleteAdapter(
    private val jdbc: JdbcTemplate,
    private val gatherings: GatheringQueryPort,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) : GatheringCommentDeletePort {
    private val writes = TransactionTemplate(transactionManager)

    override fun delete(requester: UserId, gatheringId: Long, postId: Long, commentId: Long) {
        try {
            writes.executeWithoutResult {
                // Keep the account live and take parent locks before touching the comment.
                jdbc.query(
                    "SELECT id FROM users WHERE id = ? AND deleted_at IS NULL FOR SHARE",
                    { rs, _ -> rs.getLong(1) }, requester.value,
                ).singleOrNull() ?: throw MemberApprovalRequiredException()
                jdbc.query(
                    "SELECT id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                    { rs, _ -> rs.getLong(1) }, gatheringId,
                ).singleOrNull() ?: throw GatheringCommentDeleteTargetNotFoundException()
                val week = jdbc.query(
                    """
                    SELECT activity_week FROM gathering_activity_posts
                    WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL FOR UPDATE
                    """.trimIndent(),
                    { rs, _ -> rs.getInt(1) }, postId, gatheringId,
                ).singleOrNull() ?: throw GatheringCommentDeleteTargetNotFoundException()
                val authorId = jdbc.query(
                    """
                    SELECT author_user_id FROM gathering_activity_post_comments
                    WHERE id = ? AND post_id = ? FOR UPDATE
                    """.trimIndent(),
                    { rs, _ -> rs.getLong(1) }, commentId, postId,
                ).singleOrNull() ?: throw GatheringCommentDeleteTargetNotFoundException()

                val summary = gatherings.find(gatheringId) ?: throw GatheringCommentDeleteTargetNotFoundException()
                if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) {
                    throw GatheringCommentDeleteClosedException()
                }
                val now = clock.instant()
                if (week > summary.gathering.lastActivityWeekAt(now).number) {
                    throw GatheringCommentDeleteTargetNotFoundException()
                }
                if (authorId != requester.value) throw GatheringCommentDeleteForbiddenException()
                if (summary.gathering.stateAt(now, hasMemberAtClose = true) != GatheringState.ACTIVE) {
                    throw GatheringCommentDeleteClosedException()
                }

                jdbc.update(
                    """
                    UPDATE gathering_activity_post_comments
                    SET deleted_at = greatest(?, created_at)
                    WHERE id = ? AND deleted_at IS NULL
                    """.trimIndent(), now.atOffset(ZoneOffset.UTC), commentId,
                )
            }
        } catch (failure: DataAccessException) {
            throw GatheringPersistenceException(failure)
        } catch (failure: TransactionException) {
            throw GatheringPersistenceException(failure)
        }
    }
}
