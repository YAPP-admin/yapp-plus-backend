package backend.yappplus.impromptu

import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringListKind

import backend.yappplus.impromptu.application.AdminImpromptuDetail
import backend.yappplus.impromptu.application.AdminImpromptuDetailPort
import backend.yappplus.impromptu.application.AdminImpromptuHost
import backend.yappplus.impromptu.application.AdminImpromptuParticipant
import backend.yappplus.impromptu.application.AdminImpromptuKey
import backend.yappplus.impromptu.application.AdminImpromptuListPort
import backend.yappplus.impromptu.application.AdminImpromptuRow
import backend.yappplus.impromptu.application.AdminImpromptuTab
import backend.yappplus.impromptu.application.ImpromptuDetailRow
import backend.yappplus.impromptu.application.ImpromptuParticipant
import backend.yappplus.impromptu.application.ImpromptuParticipants
import backend.yappplus.impromptu.application.ImpromptuListKey
import backend.yappplus.impromptu.application.ImpromptuListRow
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import backend.yappplus.impromptu.application.ImpromptuRecordRow
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
internal class PostgresImpromptuQueryAdapter(private val jdbc: NamedParameterJdbcTemplate) :
    ImpromptuQueryPort, AdminImpromptuListPort, AdminImpromptuDetailPort {
    override fun listAdmin(
        tab: AdminImpromptuTab,
        asOf: Instant,
        after: AdminImpromptuKey?,
        limit: Int,
    ): List<AdminImpromptuRow> = database {
        val parameters = MapSqlParameterSource()
            .addValue("asOf", asOf.atOffset(ZoneOffset.UTC))
            .addValue("limit", limit)
        val filter = when (tab) {
            AdminImpromptuTab.ONGOING -> "i.admin_hidden_at IS NULL AND $STARTS_AT > :asOf"
            AdminImpromptuTab.PAST -> "i.admin_hidden_at IS NULL AND $STARTS_AT <= :asOf"
            AdminImpromptuTab.HIDDEN -> "i.admin_hidden_at IS NOT NULL"
        }
        val seek = if (after == null) "" else {
            parameters.addValue("date", after.date)
                .addValue("hasTime", after.time != null)
                .addValue("time", after.time ?: LocalTime.MIDNIGHT)
                .addValue("id", after.id)
            """
            AND (starts_date, starts_time IS NOT NULL, COALESCE(starts_time, TIME '00:00:00'), id)
                < (:date, :hasTime, :time, :id)
            """.trimIndent()
        }
        jdbc.query(
            """
            WITH page AS (
                SELECT i.id, i.host_user_id, i.title, i.starts_date, i.starts_time, i.capacity,
                       COALESCE(i.manually_closed_at, i.recruitment_deadline_at) <= :asOf AS closed
                FROM impromptu i
                WHERE i.deleted_at IS NULL AND i.created_at <= :asOf AND $filter
                $seek
                ORDER BY $ADMIN_ORDER
                LIMIT :limit
            )
            SELECT page.*, host.name AS host_name, membership.number AS host_generation,
                   membership.position AS host_position, roster.participant_count
            FROM page
            JOIN users host ON host.id = page.host_user_id
            LEFT JOIN LATERAL (
                SELECT g.number, ms.position
                FROM memberships ms JOIN generations g ON g.id = ms.generation_id
                WHERE ms.user_id = host.id AND ms.status <> 'WITHDRAWN'
                ORDER BY g.number DESC, ms.id DESC
                LIMIT 1
            ) membership ON TRUE
            CROSS JOIN LATERAL (
                SELECT 1 + COUNT(*) AS participant_count
                FROM impromptu_participants p JOIN users participant ON participant.id = p.user_id
                WHERE p.impromptu_id = page.id AND p.user_id <> page.host_user_id AND $ACTIVE_PARTICIPANT
            ) roster
            ORDER BY $ADMIN_ORDER
            """.trimIndent(),
            parameters,
        ) { row, _ ->
            AdminImpromptuRow(
                AdminImpromptuKey(
                    row.getObject("starts_date", LocalDate::class.java),
                    row.getObject("starts_time", LocalTime::class.java),
                    row.getLong("id"),
                ),
                row.getString("title"), row.getBoolean("closed"),
                AdminImpromptuHost(
                    row.getLong("host_user_id"), row.getString("host_name"),
                    row.getObject("host_generation", Int::class.javaObjectType),
                    row.getString("host_position")?.let(Position::valueOf),
                ),
                row.getInt("participant_count"), row.getInt("capacity"),
            )
        }
    }

    override fun list(now: Instant, asOf: Instant, after: ImpromptuListKey?, limit: Int): List<ImpromptuListRow> = database {
        val parameters = MapSqlParameterSource()
            .addValue("now", now.atOffset(ZoneOffset.UTC))
            .addValue("asOf", asOf.atOffset(ZoneOffset.UTC))
            .addValue("limit", limit)
        val seek = if (after == null) "" else {
            parameters.addValue("createdAt", after.createdAt.atOffset(ZoneOffset.UTC))
                .addValue("closed", after.closed)
                .addValue("startsDate", after.startsDate)
                .addValue("startsTime", after.startsTime)
                .addValue("id", after.id)
            """
            WHERE created_at < :createdAt
               OR (created_at = :createdAt AND
                   (closed, starts_date, COALESCE(starts_time, TIME '24:00:00'), id) >
                   (:closed, :startsDate, COALESCE(CAST(:startsTime AS time), TIME '24:00:00'), :id))
            """.trimIndent()
        }
        queryPage(parameters, seek, "created_at DESC, closed, starts_date, starts_time NULLS LAST, id")
    }

    override fun listByDate(now: Instant, asOf: Instant, after: GatheringDateKey?, limit: Int): List<ImpromptuListRow> =
        database {
            val parameters = MapSqlParameterSource()
                .addValue("now", now.atOffset(ZoneOffset.UTC))
                .addValue("asOf", asOf.atOffset(ZoneOffset.UTC))
                .addValue("limit", limit)
            val seek = if (after == null) "" else {
                parameters.addValue("date", after.date)
                    .addValue("kind", GatheringListKind.IMPROMPTU.ordinal)
                    .addValue("afterKind", after.kind.ordinal)
                    .addValue("id", after.id)
                "WHERE starts_date < :date OR (starts_date = :date AND (:kind, id) > (:afterKind, :id))"
            }
            queryPage(parameters, seek, "starts_date DESC, id")
        }

    private fun queryPage(parameters: MapSqlParameterSource, seek: String, order: String): List<ImpromptuListRow> =
        jdbc.query(
            """
            WITH candidates AS (
                SELECT i.*, COALESCE(i.manually_closed_at, i.recruitment_deadline_at) <= :asOf AS closed
                FROM impromptu i JOIN users host ON host.id = i.host_user_id
                WHERE $VISIBLE AND $UPCOMING AND i.created_at <= :asOf
            ), page AS (
                SELECT * FROM candidates
                $seek
                ORDER BY $order
                LIMIT :limit
            )
            SELECT page.*, COALESCE(participants.participant_count, 0) AS participant_count
            FROM page
            LEFT JOIN (
                SELECT p.impromptu_id, COUNT(*) AS participant_count
                FROM impromptu_participants p JOIN page ON page.id = p.impromptu_id
                JOIN users participant ON participant.id = p.user_id
                WHERE $ACTIVE_PARTICIPANT
                GROUP BY p.impromptu_id
            ) participants ON participants.impromptu_id = page.id
            ORDER BY $order
            """.trimIndent(),
            parameters,
        ) { row, _ ->
            ImpromptuListRow(
                ImpromptuListKey(
                    row.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                    row.getBoolean("closed"), row.getObject("starts_date", LocalDate::class.java),
                    row.getObject("starts_time", LocalTime::class.java), row.getLong("id"),
                ),
                row.getString("title"), row.getString("body"), row.getString("thumbnail_reference"),
                row.getInt("participant_count"), row.getInt("capacity"),
            )
        }
    override fun findThumbnail(id: Long): String? = database {
        jdbc.query(
            """
            SELECT i.thumbnail_reference
            FROM impromptu i JOIN users host ON host.id = i.host_user_id
            WHERE i.id = :id AND $VISIBLE
            """.trimIndent(),
            mapOf("id" to id),
        ) { row, _ -> row.getString(1) }.singleOrNull()
    }

    override fun findAdminDetail(id: Long, now: Instant): AdminImpromptuDetail? = database {
        jdbc.query(
            """
            SELECT i.*, host.name AS host_name, membership.position, membership.generation_number,
                   COALESCE(i.manually_closed_at, i.recruitment_deadline_at) <= :now AS closed,
                   (i.host_ineligible_at IS NOT NULL OR host.deleted_at IS NOT NULL) AS host_ineligible,
                   roster.name AS participant_name, roster.joined_at, roster.is_host
            FROM impromptu i
            JOIN users host ON host.id = i.host_user_id
            LEFT JOIN LATERAL (
                SELECT ms.position, g.number AS generation_number
                FROM memberships ms JOIN generations g ON g.id = ms.generation_id
                WHERE ms.user_id = host.id AND host.deleted_at IS NULL AND ms.status <> 'WITHDRAWN'
                ORDER BY g.number DESC, ms.id DESC
                LIMIT 1
            ) membership ON TRUE
            CROSS JOIN LATERAL (
                SELECT host.id AS user_id, host.name, i.created_at AS joined_at, TRUE AS is_host
                UNION ALL
                SELECT participant.id, participant.name, p.joined_at, FALSE
                FROM impromptu_participants p JOIN users participant ON participant.id = p.user_id
                WHERE p.impromptu_id = i.id AND p.user_id <> host.id AND $ACTIVE_PARTICIPANT
            ) roster
            WHERE i.id = :id AND i.deleted_at IS NULL
            ORDER BY roster.is_host DESC, roster.joined_at, roster.user_id
            """.trimIndent(),
            mapOf("id" to id, "now" to now.atOffset(ZoneOffset.UTC)),
            ResultSetExtractor<AdminImpromptuDetail?> { row ->
                if (!row.next()) return@ResultSetExtractor null
                val detail = AdminImpromptuDetail(
                    id = row.getLong("id"),
                    title = row.getString("title"),
                    body = row.getString("body"),
                    closed = row.getBoolean("closed"),
                    capacity = row.getInt("capacity"),
                    host = AdminImpromptuHost(
                        id = row.getLong("host_user_id"),
                        name = row.getString("host_name"),
                        generation = row.getObject("generation_number", Int::class.javaObjectType),
                        position = row.getString("position")?.let(Position::valueOf),
                    ),
                    startsDate = row.getObject("starts_date", LocalDate::class.java),
                    startsTime = row.getObject("starts_time", LocalTime::class.java),
                    openChatUrl = row.getString("open_chat_url"),
                    adminHiddenAt = row.getObject("admin_hidden_at", OffsetDateTime::class.java)?.toInstant(),
                    adminHiddenReason = row.getString("admin_hidden_reason"),
                    hostIneligible = row.getBoolean("host_ineligible"),
                    participants = buildList {
                        do {
                            add(AdminImpromptuParticipant(
                                row.getString("participant_name"),
                                row.getObject("joined_at", OffsetDateTime::class.java).toInstant(),
                                row.getBoolean("is_host"),
                            ))
                        } while (row.next())
                    },
                )
                detail
            },
        )
    }

    override fun findDetail(id: Long, user: UserId, now: Instant): ImpromptuDetailRow? = database {
        jdbc.query(
            """
            SELECT i.*, COALESCE(i.manually_closed_at, i.recruitment_deadline_at) <= :now AS closed,
                   roster.participant_count,
                   CASE WHEN roster.is_participating THEN i.open_chat_url END AS visible_chat_url
            FROM impromptu i JOIN users host ON host.id = i.host_user_id
            CROSS JOIN LATERAL (
                SELECT COUNT(*) AS participant_count, BOOL_OR(p.user_id = :userId) AS is_participating
                FROM impromptu_participants p JOIN users participant ON participant.id = p.user_id
                WHERE p.impromptu_id = i.id AND $ACTIVE_PARTICIPANT
            ) roster
            WHERE i.id = :id AND $VISIBLE
            """.trimIndent(),
            mapOf("id" to id, "userId" to user.value, "now" to now.atOffset(ZoneOffset.UTC)),
        ) { row, _ ->
            ImpromptuDetailRow(
                row.getLong("id"), row.getString("title"), row.getString("body"), row.getString("thumbnail_reference"),
                row.getObject("starts_date", LocalDate::class.java), row.getObject("starts_time", LocalTime::class.java),
                row.getObject("recruitment_deadline_at", OffsetDateTime::class.java).toInstant(),
                row.getObject("manually_closed_at", OffsetDateTime::class.java)?.toInstant(),
                row.getBoolean("closed"), row.getInt("participant_count"), row.getInt("capacity"),
                row.getString("visible_chat_url"),
            )
        }.singleOrNull()
    }

    override fun findParticipants(id: Long): ImpromptuParticipants? = database {
        jdbc.query(
            """
            SELECT i.capacity, roster.user_id, roster.name, roster.position, roster.team_name, roster.is_host
            FROM impromptu i JOIN users host ON host.id = i.host_user_id
            LEFT JOIN LATERAL (
                SELECT participant.id AS user_id, participant.name, membership.position, membership.team_name,
                       p.user_id = i.host_user_id AS is_host, p.joined_at
                FROM impromptu_participants p JOIN users participant ON participant.id = p.user_id
                LEFT JOIN LATERAL (
                    SELECT ms.position, t.name AS team_name
                    FROM memberships ms JOIN generations g ON g.id = ms.generation_id
                    LEFT JOIN teams t ON t.id = ms.team_id AND t.generation_id = ms.generation_id
                        AND t.deleted_at IS NULL
                    WHERE ms.user_id = participant.id AND ms.status <> 'WITHDRAWN'
                    ORDER BY g.number DESC, ms.id DESC
                    LIMIT 1
                ) membership ON TRUE
                WHERE p.impromptu_id = i.id AND $ACTIVE_PARTICIPANT
            ) roster ON TRUE
            WHERE i.id = :id AND $VISIBLE
            ORDER BY roster.is_host DESC, roster.joined_at, roster.user_id
            """.trimIndent(),
            mapOf("id" to id),
            ResultSetExtractor<ImpromptuParticipants?> { result ->
                if (!result.next()) return@ResultSetExtractor null
                val capacity = result.getInt("capacity")
                val participants = buildList {
                    do {
                        val userId = result.getLong("user_id")
                        if (!result.wasNull()) {
                            add(
                                ImpromptuParticipant(
                                    userId, result.getString("name"), result.getString("position")?.let(Position::valueOf),
                                    result.getString("team_name"), result.getBoolean("is_host"),
                                ),
                            )
                        }
                    } while (result.next())
                }
                ImpromptuParticipants(capacity, participants)
            },
        )
    }

    override fun findRecords(id: Long): List<ImpromptuRecordRow>? = database {
        jdbc.query(
            """
            SELECT r.id, author.id AS author_id, COALESCE(author.name, '탈퇴 사용자') AS author_name,
                   r.created_at, COALESCE(r.body, '') AS body, r.photo_references
            FROM impromptu i
            JOIN users host ON host.id = i.host_user_id
            LEFT JOIN impromptu_records r ON r.impromptu_id = i.id
            LEFT JOIN users author ON author.id = r.author_user_id
                AND author.deleted_at IS NULL AND author.name IS NOT NULL
                AND (NOT EXISTS (SELECT 1 FROM memberships ms WHERE ms.user_id = author.id)
                    OR EXISTS (SELECT 1 FROM memberships ms WHERE ms.user_id = author.id AND ms.status <> 'WITHDRAWN'))
            WHERE i.id = :id AND $VISIBLE
            ORDER BY r.created_at ASC, r.id ASC
            """.trimIndent(),
            mapOf("id" to id),
            ResultSetExtractor { rows ->
                if (!rows.next()) return@ResultSetExtractor null
                buildList {
                    do {
                        val recordId = rows.getObject("id", Long::class.javaObjectType) ?: break
                        val photoReferences = rows.getArray("photo_references")
                        val references = try {
                            (photoReferences.array as Array<*>).map { it as String }
                        } finally {
                            photoReferences.free()
                        }
                        add(
                            ImpromptuRecordRow(
                                recordId, rows.getObject("author_id", Long::class.javaObjectType),
                                rows.getString("author_name"),
                                rows.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                                rows.getString("body"), references,
                            ),
                        )
                    } while (rows.next())
                }
            },
        )
    }

    private inline fun <T> database(block: () -> T): T = try {
        block()
    } catch (failure: DataAccessException) {
        throw ImpromptuUnavailableException(failure)
    }

    private companion object {
        const val VISIBLE = "i.deleted_at IS NULL AND i.host_ineligible_at IS NULL AND i.admin_hidden_at IS NULL" +
            " AND host.deleted_at IS NULL"
        const val STARTS_AT = "((i.starts_date + COALESCE(i.starts_time, TIME '24:00:00')) AT TIME ZONE 'Asia/Seoul')"
        const val UPCOMING = "$STARTS_AT > :now"
        const val ADMIN_ORDER = "starts_date DESC, starts_time DESC NULLS LAST, id DESC"
        val ACTIVE_PARTICIPANT = """
            p.cancelled_at IS NULL AND participant.deleted_at IS NULL
            AND (NOT EXISTS (SELECT 1 FROM memberships ms WHERE ms.user_id = participant.id)
                OR EXISTS (SELECT 1 FROM memberships ms WHERE ms.user_id = participant.id AND ms.status <> 'WITHDRAWN'))
        """.trimIndent()
    }
}
