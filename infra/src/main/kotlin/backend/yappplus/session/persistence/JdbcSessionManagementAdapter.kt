package backend.yappplus.session.persistence

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.DeleteSessionResult
import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionPersistenceException
import backend.yappplus.session.application.SessionDateConflictException
import backend.yappplus.session.application.SessionRecord
import backend.yappplus.user.GenerationId
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.sql.SQLException
import java.time.LocalDate
import java.time.ZoneId

@Repository
internal class JdbcSessionManagementAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : SessionManagementPort {
    override fun generationExists(generationId: GenerationId): Boolean = translatePersistenceFailure {
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM generations WHERE id = ?)",
            Boolean::class.java,
            generationId.value,
        ) ?: false
    }

    override fun insert(session: GenerationSession): SessionId = translatePersistenceFailure {
        try {
            SessionId(
                jdbcTemplate.queryForObject(
                """
                INSERT INTO sessions (
                    generation_id, name, session_type, starts_at, ends_at, location_name, location_url
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """.trimIndent(),
                Long::class.java,
                session.generationId.value,
                session.name,
                session.type.name,
                Timestamp.from(session.startsAt),
                Timestamp.from(session.endsAt),
                session.location.name,
                session.location.url,
                )!!,
            )
        } catch (exception: DataIntegrityViolationException) {
            if (exception.isSaturdaySessionConflict()) {
                throw SessionDateConflictException(
                    session.generationId,
                    session.startsAt.atZone(SESSION_ZONE).toLocalDate(),
                )
            }
            throw exception
        }
    }

    override fun activeSessionExistsOn(generationId: GenerationId, date: LocalDate): Boolean =
        translatePersistenceFailure {
            val startsAt = date.atStartOfDay(SESSION_ZONE).toInstant()
            val endsAt = date.plusDays(1).atStartOfDay(SESSION_ZONE).toInstant()
            jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM sessions
                    WHERE generation_id = ?
                      AND starts_at >= ?
                      AND starts_at < ?
                      AND deleted_at IS NULL
                )
                """.trimIndent(),
                Boolean::class.java,
                generationId.value,
                Timestamp.from(startsAt),
                Timestamp.from(endsAt),
            ) ?: false
        }

    override fun findActive(generationId: GenerationId): List<SessionRecord> = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT s.id,
                   s.generation_id,
                   s.name,
                   s.session_type,
                   s.starts_at,
                   s.ends_at,
                   s.location_name,
                   s.location_url,
                   (code_state.session_id IS NOT NULL) AS attendance_started,
                   COUNT(attendance.id)::int AS total_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'PRESENT')::int AS present_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'ABSENT')::int AS absent_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'UNDECIDED')::int AS undecided_count
            FROM sessions s
            LEFT JOIN session_attendance_code_states code_state
              ON code_state.session_id = s.id
             AND code_state.generation_id = s.generation_id
            LEFT JOIN attendance_records attendance
              ON attendance.session_id = s.id
             AND attendance.generation_id = s.generation_id
            WHERE s.generation_id = ?
              AND s.deleted_at IS NULL
            GROUP BY s.id, s.generation_id, s.name, s.session_type, s.starts_at, s.ends_at,
                     s.location_name, s.location_url, code_state.session_id
            ORDER BY s.starts_at, s.id
            """.trimIndent(),
            sessionRowMapper,
            generationId.value,
        )
    }

    override fun delete(generationId: GenerationId, sessionId: SessionId): DeleteSessionResult =
        translatePersistenceFailure {
            val active = jdbcTemplate.query(
                """
                SELECT id
                FROM sessions
                WHERE id = ? AND generation_id = ? AND deleted_at IS NULL
                FOR UPDATE
                """.trimIndent(),
                { resultSet: ResultSet, _: Int -> resultSet.getLong("id") },
                sessionId.value,
                generationId.value,
            ).singleOrNull()
                ?: return@translatePersistenceFailure DeleteSessionResult.NOT_FOUND

            val hasAttendance = jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1 FROM session_attendance_code_states WHERE session_id = ? AND generation_id = ?
                ) OR EXISTS (
                    SELECT 1 FROM attendance_records WHERE session_id = ? AND generation_id = ?
                ) OR EXISTS (
                    SELECT 1 FROM attendance_reports WHERE target_session_id = ? AND generation_id = ?
                )
                """.trimIndent(),
                Boolean::class.java,
                active,
                generationId.value,
                active,
                generationId.value,
                active,
                generationId.value,
            ) ?: false
            if (hasAttendance) return@translatePersistenceFailure DeleteSessionResult.CONFLICT

            jdbcTemplate.update(
                "UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                sessionId.value,
            )
            DeleteSessionResult.DELETED
        }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        val sessionRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
            SessionRecord(
                session = GenerationSession(
                    id = SessionId(resultSet.getLong("id")),
                    generationId = GenerationId(resultSet.getLong("generation_id")),
                    name = resultSet.getString("name"),
                    type = SessionType.valueOf(resultSet.getString("session_type")),
                    startsAt = resultSet.getTimestamp("starts_at").toInstant(),
                    endsAt = resultSet.getTimestamp("ends_at").toInstant(),
                    location = SessionLocation(
                        name = resultSet.getString("location_name"),
                        url = resultSet.getString("location_url"),
                    ),
                ),
                attendanceStarted = resultSet.getBoolean("attendance_started"),
                totalCount = resultSet.getInt("total_count"),
                presentCount = resultSet.getInt("present_count"),
                absentCount = resultSet.getInt("absent_count"),
                undecidedCount = resultSet.getInt("undecided_count"),
            )
        }
    }
}

private const val SATURDAY_SESSION_UNIQUE_INDEX = "uk_sessions_active_generation_saturday_date"

private fun DataIntegrityViolationException.isSaturdaySessionConflict(): Boolean =
    generateSequence<Throwable>(this) { it.cause }
        .filterIsInstance<SQLException>()
        .any { it.sqlState == "23505" && it.message.orEmpty().contains(SATURDAY_SESSION_UNIQUE_INDEX) }

internal inline fun <T> translatePersistenceFailure(block: () -> T): T = try {
    block()
} catch (exception: DataAccessException) {
    throw SessionPersistenceException(exception)
}
