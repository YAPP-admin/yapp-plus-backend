package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.gathering.application.GatheringActivityPost
import backend.yappplus.gathering.application.GatheringActivityQueryPort
import backend.yappplus.gathering.application.GatheringActivitySnapshot
import backend.yappplus.gathering.application.GatheringCapacityReachedException
import backend.yappplus.gathering.application.GatheringCommandPort
import backend.yappplus.gathering.application.GatheringMembershipClosedException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostAnchor
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.gathering.application.GatheringSummary
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
class PostgresGatheringAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) : GatheringCommandPort, GatheringQueryPort, GatheringActivityQueryPort {
    private val writes = TransactionTemplate(transactionManager)
    private val activityReads = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    override fun create(definition: GatheringDefinition): Gathering = persistence {
        val createdAt = now()
        val stored = definition.copy(recruitmentClosesAt = definition.recruitmentClosesAt.truncatedTo(ChronoUnit.MICROS))
        stored.requireClosingAfterCreation(createdAt)
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                    created_at, recruitment_closes_at)
            VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
            """.trimIndent(),
            Long::class.java, stored.leaderId.value, stored.title, stored.subtitle,
            stored.thumbnailReference, stored.capacity, createdAt.atOffset(ZoneOffset.UTC),
            stored.recruitmentClosesAt.atOffset(ZoneOffset.UTC),
        ))
        Gathering(id, stored, createdAt)
    }

    override fun find(id: Long): GatheringSummary? = persistence { findAt(id, now()) }

    override fun readActivity(
        gatheringId: Long,
        requester: UserId,
        now: Instant,
        after: GatheringPostAnchor?,
        limit: Int,
    ): GatheringActivitySnapshot? = persistence {
        activityReads.execute {
            val summary = findAt(gatheringId, now) ?: return@execute null
            if (summary.state == GatheringState.RECRUITING || summary.state == GatheringState.REJECTED) {
                return@execute GatheringActivitySnapshot(summary, false, emptySet(), emptyList())
            }

            val lastWeek = summary.gathering.lastActivityWeekAt(now).number
            val completedWeeks = jdbc.query(
                """
                SELECT DISTINCT activity_week
                FROM gathering_activity_posts
                WHERE gathering_id = ? AND activity_week <= ? AND deleted_at IS NULL
                """.trimIndent(),
                { rs, _ -> GatheringWeek(rs.getInt(1)) }, gatheringId, lastWeek,
            ).toSet()
            val isParticipant = summary.state == GatheringState.ACTIVE &&
                (summary.gathering.definition.leaderId == requester || memberExists(gatheringId, requester))
            GatheringActivitySnapshot(
                summary, isParticipant, completedWeeks, activityPosts(gatheringId, requester, lastWeek, after, limit),
            )
        }
    }

    private fun activityPosts(
        gatheringId: Long,
        requester: UserId,
        lastWeek: Int,
        after: GatheringPostAnchor?,
        limit: Int,
    ): List<GatheringActivityPost> {
        val boundary = if (after == null) "" else "AND (p.activity_week, p.created_at, p.id) < (?, ?, ?)"
        val args = buildList {
            add(gatheringId)
            add(lastWeek)
            if (after != null) {
                add(after.week.number)
                add(after.createdAt.atOffset(ZoneOffset.UTC))
                add(after.id)
            }
            add(limit)
            add(requester.value)
        }
        return jdbc.query(
            """
            WITH page AS (
                SELECT p.*
                FROM gathering_activity_posts p
                WHERE p.gathering_id = ? AND p.activity_week <= ? AND p.deleted_at IS NULL
                $boundary
                ORDER BY p.activity_week DESC, p.created_at DESC, p.id DESC
                LIMIT ?
            )
            SELECT p.id, p.activity_week, p.created_at, p.author_user_id, author.name, p.body,
                   p.photo_references[1:3] AS preview_photos,
                   cardinality(p.photo_references) AS photo_count,
                   likes.total AS like_count, likes.mine AS liked_by_me,
                   (SELECT count(*) FROM gathering_activity_post_comments c
                    WHERE c.post_id = p.id AND c.deleted_at IS NULL) AS comment_count
            FROM page p
            JOIN users author ON author.id = p.author_user_id
            CROSS JOIN LATERAL (
                SELECT count(*) AS total, coalesce(bool_or(l.user_id = ?), false) AS mine
                FROM gathering_activity_post_likes l
                WHERE l.post_id = p.id
            ) likes
            ORDER BY p.activity_week DESC, p.created_at DESC, p.id DESC
            """.trimIndent(),
            { rs, _ -> rs.activityPost() },
            *args.toTypedArray(),
        )
    }

    private fun ResultSet.activityPost(): GatheringActivityPost {
        val photos = getArray("preview_photos")
        val references = try {
            (photos.array as Array<*>).map { it as String }
        } finally {
            photos.free()
        }
        return GatheringActivityPost(
            anchor = GatheringPostAnchor(
                GatheringWeek(getInt("activity_week")),
                getObject("created_at", OffsetDateTime::class.java).toInstant(),
                getLong("id"),
            ),
            authorId = UserId(getLong("author_user_id")),
            authorName = getString("name"),
            body = getString("body"),
            photoPreviewReferences = references,
            photoCount = getInt("photo_count"),
            likeCount = getLong("like_count"),
            commentCount = getLong("comment_count"),
            likedByMe = getBoolean("liked_by_me"),
        )
    }

    override fun list(afterId: Long?, limit: Int): List<GatheringSummary> = persistence {
        require(limit > 0) { "Gathering query limit must be positive." }
        val now = now()
        jdbc.query(
            "$SUMMARY_SQL AND g.id > ? ORDER BY g.id LIMIT ?",
            { rs, _ -> rs.summaryAt(now) }, afterId ?: Long.MIN_VALUE, limit,
        )
    }

    override fun listByRecruitment(
        asOf: Instant,
        after: GatheringRecruitmentAnchor?,
        limit: Int,
    ): List<GatheringSummary> = persistence {
        require(limit > 0) { "Gathering query limit must be positive." }
        val cutoff = asOf.atOffset(ZoneOffset.UTC)
        val conditions = if (after == null) "" else {
            "AND ($RECRUITMENT_ORDER) > (?, ?, ?)"
        }
        val parameters = if (after == null) {
            arrayOf(cutoff, cutoff, limit)
        } else {
            arrayOf(cutoff, cutoff, after.closesAt <= asOf, after.closesAt.atOffset(ZoneOffset.UTC), after.id, cutoff, limit)
        }
        jdbc.query(
            """
            $SUMMARY_SQL
              AND g.created_at <= ?
              $conditions
            ORDER BY $RECRUITMENT_ORDER
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> rs.summaryAt(asOf) },
            *parameters,
        )
    }

    override fun addMember(gatheringId: Long, userId: UserId) {
        persistence {
            writes.executeWithoutResult {
                // The same lock must be held by any writer that changes capacity or the recruitment deadline.
                val leaderId = jdbc.query(
                    "SELECT leader_user_id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                    { rs, _ -> rs.getLong(1) }, gatheringId,
                ).singleOrNull() ?: throw GatheringNotFoundException()
                if (userId.value == leaderId || memberExists(gatheringId, userId)) return@executeWithoutResult

                val now = now()
                val summary = findAt(gatheringId, now) ?: throw GatheringNotFoundException()
                if (summary.state != GatheringState.RECRUITING && summary.state != GatheringState.ACTIVE) {
                    throw GatheringMembershipClosedException()
                }
                if (summary.participantCount >= summary.gathering.definition.capacity) {
                    throw GatheringCapacityReachedException()
                }
                jdbc.update(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    gatheringId, leaderId, userId.value, now.atOffset(ZoneOffset.UTC),
                )
            }
        }
    }

    private fun findAt(id: Long, now: Instant): GatheringSummary? = jdbc.query(
        "$SUMMARY_SQL AND g.id = ?", { rs, _ -> rs.summaryAt(now) }, id,
    ).singleOrNull()

    private fun memberExists(gatheringId: Long, userId: UserId): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM gathering_members WHERE gathering_id = ? AND user_id = ?)",
        Boolean::class.java, gatheringId, userId.value,
    ) == true

    private fun ResultSet.summaryAt(now: Instant): GatheringSummary {
        val definition = GatheringDefinition(
            leaderId = UserId(getLong("leader_user_id")),
            title = getString("title"),
            subtitle = getString("subtitle"),
            thumbnailReference = getString("thumbnail_reference"),
            capacity = getInt("capacity"),
            recruitmentClosesAt = getObject("recruitment_closes_at", OffsetDateTime::class.java).toInstant(),
        )
        val gathering = Gathering(
            id = getLong("id"),
            definition = definition,
            createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
            activityEndedAt = getObject("activity_ended_at", OffsetDateTime::class.java)?.toInstant(),
        )
        return GatheringSummary(
            gathering, getInt("member_count") + 1, gathering.stateAt(now, getBoolean("has_member_at_close")),
        )
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private inline fun <T> persistence(block: () -> T): T = try {
        block()
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }

    private companion object {
        const val RECRUITMENT_ORDER = "(g.recruitment_closes_at <= ?), g.recruitment_closes_at, g.id"

        val SUMMARY_SQL = """
            SELECT g.*, participants.member_count, participants.has_member_at_close
            FROM gatherings g
            CROSS JOIN LATERAL (
                SELECT count(*) AS member_count,
                       coalesce(bool_or(m.joined_at < g.recruitment_closes_at), false) AS has_member_at_close
                FROM gathering_members m
                WHERE m.gathering_id = g.id
            ) participants
            WHERE g.deleted_at IS NULL
        """.trimIndent()
    }
}
