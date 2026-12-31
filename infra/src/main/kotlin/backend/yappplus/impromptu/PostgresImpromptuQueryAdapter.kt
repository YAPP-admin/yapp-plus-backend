package backend.yappplus.impromptu

import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringListKind

import backend.yappplus.impromptu.application.ImpromptuListKey
import backend.yappplus.impromptu.application.ImpromptuListRow
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
internal class PostgresImpromptuQueryAdapter(private val jdbc: NamedParameterJdbcTemplate) : ImpromptuQueryPort {
    override fun list(today: LocalDate, asOf: Instant, after: ImpromptuListKey?, limit: Int): List<ImpromptuListRow> = database {
        val parameters = MapSqlParameterSource()
            .addValue("today", today)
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

    override fun listByDate(today: LocalDate, asOf: Instant, after: GatheringDateKey?, limit: Int): List<ImpromptuListRow> =
        database {
            val parameters = MapSqlParameterSource()
                .addValue("today", today)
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
                WHERE $VISIBLE AND i.created_at <= :asOf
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
                WHERE p.cancelled_at IS NULL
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
    override fun findThumbnail(id: Long, today: LocalDate): String? = database {
        jdbc.query(
            """
            SELECT i.thumbnail_reference
            FROM impromptu i JOIN users host ON host.id = i.host_user_id
            WHERE i.id = :id AND $VISIBLE
            """.trimIndent(),
            mapOf("id" to id, "today" to today),
        ) { row, _ -> row.getString(1) }.singleOrNull()
    }

    private inline fun <T> database(block: () -> T): T = try {
        block()
    } catch (failure: DataAccessException) {
        throw ImpromptuUnavailableException(failure)
    }

    private companion object {
        const val VISIBLE = "i.deleted_at IS NULL AND i.host_ineligible_at IS NULL AND i.admin_hidden_at IS NULL" +
            " AND host.deleted_at IS NULL AND i.starts_date > :today"
    }
}
