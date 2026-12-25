package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.gathering.application.AdminGatheringCertificationPort
import backend.yappplus.gathering.application.AdminGatheringCertificationSnapshot
import backend.yappplus.gathering.application.GatheringCertificationPost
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
import java.time.ZoneOffset

@Repository
class PostgresAdminGatheringCertificationAdapter(
    private val jdbc: JdbcTemplate,
    private val gatherings: PostgresGatheringAdapter,
    transactionManager: PlatformTransactionManager,
) : AdminGatheringCertificationPort {
    private val reads = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    override fun readCertification(gatheringId: Long, now: Instant): AdminGatheringCertificationSnapshot? = try {
        reads.execute {
            val summary = gatherings.findAt(gatheringId, now) ?: return@execute null
            if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) {
                return@execute AdminGatheringCertificationSnapshot(summary, null, emptyMap())
            }

            val leaderName = jdbc.queryForObject(
                "SELECT name FROM users WHERE id = ?", String::class.java, summary.gathering.definition.leaderId.value,
            )
            val firstPostsByWeek = jdbc.query(
                """
                SELECT DISTINCT ON (p.activity_week) p.activity_week, p.id, p.created_at, author.name
                FROM gathering_activity_posts p
                JOIN users author ON author.id = p.author_user_id
                WHERE p.gathering_id = ? AND p.activity_week <= ? AND p.created_at <= ? AND p.deleted_at IS NULL
                ORDER BY p.activity_week, p.created_at, p.id
                """.trimIndent(),
                { rs, _ ->
                    GatheringWeek(rs.getInt("activity_week")) to GatheringCertificationPost(
                        id = rs.getLong("id"),
                        authorName = rs.getString("name"),
                        createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                    )
                },
                gatheringId, summary.gathering.lastActivityWeekAt(now).number, now.atOffset(ZoneOffset.UTC),
            ).toMap()
            AdminGatheringCertificationSnapshot(summary, leaderName, firstPostsByWeek, gatherings.findParticipationTarget(gatheringId))
        }
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }
}
