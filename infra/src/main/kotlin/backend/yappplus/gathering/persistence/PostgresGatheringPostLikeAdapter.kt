package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostLikePort
import backend.yappplus.gathering.application.GatheringPostLikesClosedException
import backend.yappplus.gathering.application.GatheringPostLikeState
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

@Repository
internal class PostgresGatheringPostLikeAdapter(
    private val jdbc: JdbcTemplate,
    private val gatherings: GatheringQueryPort,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) : GatheringPostLikePort {
    private val writes = TransactionTemplate(transactionManager)

    override fun setLike(gatheringId: Long, postId: Long, requester: UserId, liked: Boolean): GatheringPostLikeState = try {
        checkNotNull(writes.execute {
            // Lock the live account against withdrawal, then take the shared gathering → post locks.
            jdbc.query(
                "SELECT id FROM users WHERE id = ? AND deleted_at IS NULL FOR SHARE",
                { rs, _ -> rs.getLong(1) }, requester.value,
            ).singleOrNull() ?: throw MemberApprovalRequiredException()
            jdbc.query(
                "SELECT id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                { rs, _ -> rs.getLong(1) }, gatheringId,
            ).singleOrNull() ?: throw GatheringNotFoundException()
            val postWeek = jdbc.query(
                """
                SELECT activity_week FROM gathering_activity_posts
                WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL
                FOR UPDATE
                """.trimIndent(),
                { rs, _ -> rs.getInt(1) }, postId, gatheringId,
            ).singleOrNull() ?: throw GatheringNotFoundException()

            val summary = gatherings.find(gatheringId) ?: throw GatheringNotFoundException()
            if (summary.state == GatheringState.ACTIVE || summary.state == GatheringState.ENDED) {
                if (postWeek > summary.gathering.lastActivityWeekAt(clock.instant()).number) throw GatheringNotFoundException()
            }
            if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) throw GatheringPostLikesClosedException()

            if (liked) {
                jdbc.update(
                    """
                    INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)
                    ON CONFLICT (post_id, user_id) DO NOTHING
                    """.trimIndent(), postId, requester.value,
                )
            } else {
                jdbc.update(
                    "DELETE FROM gathering_activity_post_likes WHERE post_id = ? AND user_id = ?", postId, requester.value,
                )
            }

            val count = checkNotNull(jdbc.queryForObject(
                "SELECT count(*) FROM gathering_activity_post_likes WHERE post_id = ?", Long::class.java, postId,
            ))
            GatheringPostLikeState(likedByMe = liked, likeCount = count)
        })
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }
}
