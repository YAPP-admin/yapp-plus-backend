package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.application.GatheringParticipationTarget
import backend.yappplus.gathering.application.GatheringTargetGeneration
import backend.yappplus.gathering.application.GatheringMemberCategory
import backend.yappplus.gathering.application.GatheringCertificationStatus
import backend.yappplus.gathering.application.AdminGatheringListCriteria
import backend.yappplus.gathering.application.AdminGatheringListEntry
import backend.yappplus.gathering.application.AdminGatheringListPort
import backend.yappplus.gathering.application.AdminGatheringListResult
import backend.yappplus.gathering.application.AdminGatheringTab
import backend.yappplus.gathering.application.GatheringPersistenceException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class PostgresAdminGatheringListAdapter(jdbc: JdbcTemplate) : AdminGatheringListPort {
    private val jdbc = NamedParameterJdbcTemplate(jdbc)

    override fun list(criteria: AdminGatheringListCriteria, limit: Int): AdminGatheringListResult {
        val parameters = MapSqlParameterSource()
            .addValue("generationId", criteria.generationId)
            .addValue("asOf", criteria.asOf.atOffset(ZoneOffset.UTC))
            .addValue("activeSince", Gathering.earliestActiveRecruitmentClosingAt(criteria.asOf).atOffset(ZoneOffset.UTC))
            .addValue("query", criteria.query)
            .addValue("operating", criteria.tab == AdminGatheringTab.OPERATING)
            .addValue("limit", limit)
        val boundary = criteria.after?.let { after ->
            parameters.addValue("afterActive", after.active)
                .addValue("afterCreatedAt", after.createdAt.atOffset(ZoneOffset.UTC))
                .addValue("afterId", after.id)
            "AND (active, created_at, id) < (:afterActive, :afterCreatedAt, :afterId)"
        }.orEmpty()
        return try {
            jdbc.query(
                """
                WITH filtered AS (
                    SELECT g.id, g.title, leader.name AS leader_name, g.capacity,
                           g.created_at, g.recruitment_closes_at, g.opening_generation_id,
                           g.activity_start_date, g.activity_end_date, g.subtitle, g.open_chat_url, g.thumbnail_reference,
                           members.participant_count,
                           CASE
                               WHEN g.capacity IS NULL AND g.recruitment_closes_at > :asOf THEN 'SCHEDULED'
                               WHEN g.recruitment_closes_at > :asOf THEN 'RECRUITING'
                               WHEN g.capacity IS NOT NULL AND NOT members.had_member_at_close THEN 'REJECTED'
                               WHEN (g.activity_end_date IS NULL AND g.recruitment_closes_at < :activeSince)
                                 OR g.activity_end_date < (CAST(:asOf AS timestamptz) AT TIME ZONE 'Asia/Seoul')::date
                                 OR g.activity_ended_at <= :asOf THEN 'ENDED'
                               ELSE 'ACTIVE'
                           END AS state
                    FROM gatherings g
                    JOIN users leader ON leader.id = g.leader_user_id
                    CROSS JOIN LATERAL (
                        SELECT (count(*) + 1)::integer AS participant_count,
                               coalesce(bool_or(m.joined_at < g.recruitment_closes_at), false) AS had_member_at_close
                        FROM gathering_members m
                        WHERE m.gathering_id = g.id AND m.joined_at <= :asOf
                    ) members
                    WHERE EXISTS (SELECT 1 FROM generations WHERE id = :generationId)
                      AND (g.opening_generation_id = :generationId OR g.opening_generation_id IS NULL)
                      AND g.deleted_at IS NULL AND g.created_at <= :asOf
                      AND (
                          strpos(lower(g.title), lower(:query)) > 0
                          OR strpos(lower(leader.name), lower(:query)) > 0
                      )
                ),
                classified AS (
                    SELECT *, state = 'ACTIVE' AS active, state IN ('ACTIVE', 'RECRUITING', 'SCHEDULED') AS operating
                    FROM filtered
                ),
                counts AS (
                    SELECT count(*) FILTER (WHERE operating) AS operating_count,
                           count(*) FILTER (WHERE NOT operating) AS ended_count
                    FROM classified
                ),
                page AS (
                    SELECT * FROM classified
                    WHERE operating = :operating
                    $boundary
                    ORDER BY active DESC, created_at DESC, id DESC
                    LIMIT :limit
                )
                SELECT page.*, counts.operating_count, counts.ended_count,
                       ARRAY(SELECT gen.id FROM gathering_target_generations target
                             JOIN generations gen ON gen.id = target.generation_id
                             WHERE target.gathering_id = page.id ORDER BY gen.number DESC) AS target_ids,
                       ARRAY(SELECT gen.number FROM gathering_target_generations target
                             JOIN generations gen ON gen.id = target.generation_id
                             WHERE target.gathering_id = page.id ORDER BY gen.number DESC) AS target_numbers,
                       ARRAY(SELECT member_category FROM gathering_target_member_categories
                             WHERE gathering_id = page.id) AS categories,
                       CASE WHEN page.active THEN EXISTS (
                           SELECT 1 FROM gathering_activity_posts p
                           WHERE p.gathering_id = page.id AND p.deleted_at IS NULL AND p.created_at <= :asOf
                             AND p.activity_week = 1 + (
                                 date_trunc('week', CAST(:asOf AS timestamptz) AT TIME ZONE 'Asia/Seoul')::date -
                                 date_trunc('week', page.recruitment_closes_at AT TIME ZONE 'Asia/Seoul')::date
                             ) / 7
                       ) END AS certified
                FROM counts LEFT JOIN page ON true
                ORDER BY page.active DESC, page.created_at DESC, page.id DESC
                """.trimIndent(),
                parameters,
                ResultSetExtractor { rows ->
                    check(rows.next())
                    val operating = rows.getLong("operating_count")
                    val ended = rows.getLong("ended_count")
                    val items = buildList {
                        do {
                            val id = rows.getLong("id")
                            if (!rows.wasNull()) add(rows.toEntry(id))
                        } while (rows.next())
                    }
                    AdminGatheringListResult(items, operating, ended)
                },
            )
        } catch (failure: DataAccessException) {
            throw GatheringPersistenceException(failure)
        }
    }

    private fun ResultSet.toEntry(id: Long) = AdminGatheringListEntry(
        id = id,
        title = getString("title"),
        leaderName = getString("leader_name"),
        participantCount = getInt("participant_count"),
        capacity = getObject("capacity", Int::class.javaObjectType),
        state = GatheringState.valueOf(getString("state")),
        createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        recruitmentClosesAt = getObject("recruitment_closes_at", OffsetDateTime::class.java).toInstant(),
        openingGenerationId = getObject("opening_generation_id", Long::class.javaObjectType),
        startDate = getObject("activity_start_date", java.time.LocalDate::class.java),
        endDate = getObject("activity_end_date", java.time.LocalDate::class.java),
        description = getString("subtitle"),
        openChatUrl = getString("open_chat_url"),
        thumbnailReference = getString("thumbnail_reference"),
        participationTarget = target(),
        currentWeekStatus = getObject("certified", Boolean::class.javaObjectType)?.let {
            if (it) GatheringCertificationStatus.COMPLETED else GatheringCertificationStatus.IN_PROGRESS
        },
    )

    private fun ResultSet.target(): GatheringParticipationTarget? {
        val ids = arrayValues("target_ids")
        val numbers = arrayValues("target_numbers")
        val generations = ids.zip(numbers) { id, number -> GatheringTargetGeneration(id as Long, number as Int) }
        val categories = arrayValues("categories").map { GatheringMemberCategory.valueOf(it as String) }.sorted()
        return if (generations.isEmpty() && categories.isEmpty()) null else GatheringParticipationTarget(generations, categories)
    }

    private fun ResultSet.arrayValues(column: String): Array<*> {
        val values = getArray(column)
        return try {
            values.array as Array<*>
        } finally {
            values.free()
        }
    }
}
