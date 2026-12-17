package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.DeleteGatheringPostPort
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostDeleteClosedException
import backend.yappplus.gathering.application.GatheringPostDeleteForbiddenException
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
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
internal class PostgresGatheringPostDeleteAdapter(
    private val jdbc: JdbcTemplate,
    private val gatherings: GatheringQueryPort,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) : DeleteGatheringPostPort {
    private val writes = TransactionTemplate(transactionManager)

    override fun delete(gatheringId: Long, postId: Long, requester: UserId) {
        try {
            writes.executeWithoutResult {
                // Match the lock order of other post writers and serialize with account withdrawal.
                jdbc.query(
                    "SELECT id FROM users WHERE id = ? AND deleted_at IS NULL FOR SHARE",
                    { rs, _ -> rs.getLong(1) }, requester.value,
                ).singleOrNull() ?: throw MemberApprovalRequiredException()
                val leaderId = jdbc.query(
                    "SELECT leader_user_id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                    { rs, _ -> rs.getLong(1) }, gatheringId,
                ).singleOrNull() ?: throw GatheringActivityPostNotFoundException()
                val post = jdbc.query(
                    """
                    SELECT author_user_id, activity_week, created_at
                    FROM gathering_activity_posts
                    WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL
                    FOR UPDATE
                    """.trimIndent(),
                    { rs, _ ->
                        LockedPost(
                            rs.getLong("author_user_id"),
                            rs.getInt("activity_week"),
                            rs.getObject("created_at", OffsetDateTime::class.java),
                        )
                    },
                    postId, gatheringId,
                ).singleOrNull() ?: throw GatheringActivityPostNotFoundException()

                if (post.authorId != requester.value || (leaderId != requester.value && !isMember(gatheringId, requester))) {
                    throw GatheringPostDeleteForbiddenException()
                }

                val summary = gatherings.find(gatheringId) ?: throw GatheringActivityPostNotFoundException()
                val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
                val gathering = summary.gathering
                // ACTIVE establishes that a member joined before close. Recheck with the timestamp used for deletion.
                if (summary.state != GatheringState.ACTIVE || gathering.stateAt(now, hasMemberAtClose = true) != GatheringState.ACTIVE) {
                    throw GatheringPostDeleteClosedException()
                }
                val deletedAt = now.atOffset(ZoneOffset.UTC)
                if (post.week > gathering.lastActivityWeekAt(now).number || post.createdAt.isAfter(deletedAt)) {
                    throw GatheringActivityPostNotFoundException()
                }
                jdbc.update(
                    "UPDATE gathering_activity_posts SET deleted_at = ? WHERE id = ?",
                    deletedAt, postId,
                )
            }
        } catch (failure: DataAccessException) {
            throw GatheringPersistenceException(failure)
        } catch (failure: TransactionException) {
            throw GatheringPersistenceException(failure)
        }
    }

    private fun isMember(gatheringId: Long, requester: UserId): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM gathering_members WHERE gathering_id = ? AND user_id = ?)",
        Boolean::class.java, gatheringId, requester.value,
    ) == true

    private data class LockedPost(val authorId: Long, val week: Int, val createdAt: OffsetDateTime)
}
