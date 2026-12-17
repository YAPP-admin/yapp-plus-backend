package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.GatheringCapacityReachedException
import backend.yappplus.gathering.application.GatheringCommandPort
import backend.yappplus.gathering.application.GatheringMembershipClosedException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringParticipant
import backend.yappplus.gathering.application.GatheringParticipantRole
import backend.yappplus.gathering.application.GatheringParticipants
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.gathering.application.GatheringSummary
import backend.yappplus.user.UserId
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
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
) : GatheringCommandPort, GatheringQueryPort {
    private val writes = TransactionTemplate(transactionManager)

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

    override fun findParticipants(id: Long): GatheringParticipants? = persistence {
        jdbc.query(PARTICIPANTS_SQL, ResultSetExtractor { rows ->
            if (!rows.next()) {
                null
            } else {
                val title = rows.getString("title")
                val subtitle = rows.getString("subtitle")
                val thumbnailReference = rows.getString("thumbnail_reference")
                val capacity = rows.getInt("capacity")
                val participants = buildList {
                    do {
                        val name = rows.getString("name") ?: continue
                        val role = if (rows.getBoolean("is_leader")) GatheringParticipantRole.LEADER else GatheringParticipantRole.MEMBER
                        add(GatheringParticipant(
                            name, role, rows.getObject("generation_number", Int::class.javaObjectType),
                            rows.getString("position")?.let(Position::valueOf),
                        ))
                    } while (rows.next())
                }
                GatheringParticipants(title, subtitle, thumbnailReference, capacity, participants)
            }
        }, id)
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
        onlyRecruitingOrActive: Boolean,
    ): List<GatheringSummary> = persistence {
        require(limit > 0) { "Gathering query limit must be positive." }
        val cutoff = asOf.atOffset(ZoneOffset.UTC)
        val visibilityCondition = if (onlyRecruitingOrActive) {
            """AND (g.recruitment_closes_at > ? OR
                    (participants.has_member_at_close AND g.recruitment_closes_at >= ?))"""
        } else ""
        val cursorCondition = if (after == null) "" else {
            "AND ($RECRUITMENT_ORDER) > (?, ?, ?)"
        }
        val parameters = buildList {
            add(cutoff)
            if (onlyRecruitingOrActive) {
                add(cutoff)
                add(Gathering.earliestActiveRecruitmentClosingAt(asOf).atOffset(ZoneOffset.UTC))
            }
            if (after != null) {
                add(cutoff)
                add(after.closesAt <= asOf)
                add(after.closesAt.atOffset(ZoneOffset.UTC))
                add(after.id)
            }
            add(cutoff)
            add(limit)
        }
        jdbc.query(
            """
            $SUMMARY_SQL
              AND g.created_at <= ?
              $visibilityCondition
              $cursorCondition
            ORDER BY $RECRUITMENT_ORDER
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> rs.summaryAt(asOf) },
            *parameters.toTypedArray(),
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
        val PARTICIPANTS_SQL = """
            SELECT g.title, g.subtitle, g.thumbnail_reference, g.capacity,
                   participant.name, participant.is_leader, representative.generation_number, representative.position
            FROM gatherings g
            LEFT JOIN LATERAL (
                SELECT u.id, u.name, roster.joined_at, roster.is_leader
                FROM (
                    SELECT g.leader_user_id AS user_id, g.created_at AS joined_at, true AS is_leader
                    UNION ALL
                    SELECT gm.user_id, gm.joined_at, false FROM gathering_members gm WHERE gm.gathering_id = g.id
                ) roster
                JOIN users u ON u.id = roster.user_id AND u.deleted_at IS NULL
                WHERE NOT EXISTS (SELECT 1 FROM memberships past WHERE past.user_id = u.id)
                   OR EXISTS (SELECT 1 FROM memberships active WHERE active.user_id = u.id AND active.status <> 'WITHDRAWN')
            ) participant ON true
            LEFT JOIN LATERAL (
                SELECT gen.number AS generation_number, ms.position
                FROM memberships ms
                JOIN generations gen ON gen.id = ms.generation_id
                WHERE ms.user_id = participant.id AND ms.status <> 'WITHDRAWN'
                ORDER BY gen.number DESC
                LIMIT 1
            ) representative ON true
            WHERE g.id = ? AND g.deleted_at IS NULL
            ORDER BY participant.is_leader DESC, participant.joined_at, participant.id
        """.trimIndent()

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
