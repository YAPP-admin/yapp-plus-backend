package backend.yappplus.session.persistence

import backend.yappplus.session.CohortSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.DeleteSessionResult
import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionPersistenceException
import backend.yappplus.session.application.SessionRecord
import backend.yappplus.user.CohortId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp

@Repository
internal class JdbcSessionManagementAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : SessionManagementPort {
    override fun cohortExists(cohortId: CohortId): Boolean = translatePersistenceFailure {
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM cohorts WHERE id = ?)",
            Boolean::class.java,
            cohortId.value,
        ) ?: false
    }

    override fun insert(session: CohortSession): SessionId = translatePersistenceFailure {
        SessionId(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO sessions (
                    cohort_id, name, session_type, starts_at, ends_at, location_name, location_url
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """.trimIndent(),
                Long::class.java,
                session.cohortId.value,
                session.name,
                session.type.name,
                Timestamp.from(session.startsAt),
                Timestamp.from(session.endsAt),
                session.location.name,
                session.location.url,
            )!!,
        )
    }

    override fun findActive(cohortId: CohortId): List<SessionRecord> = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT s.id,
                   s.cohort_id,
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
             AND code_state.cohort_id = s.cohort_id
            LEFT JOIN attendance_records attendance
              ON attendance.session_id = s.id
             AND attendance.cohort_id = s.cohort_id
            WHERE s.cohort_id = ?
              AND s.deleted_at IS NULL
            GROUP BY s.id, s.cohort_id, s.name, s.session_type, s.starts_at, s.ends_at,
                     s.location_name, s.location_url, code_state.session_id
            ORDER BY s.starts_at, s.id
            """.trimIndent(),
            sessionRowMapper,
            cohortId.value,
        )
    }

    override fun delete(cohortId: CohortId, sessionId: SessionId): DeleteSessionResult =
        translatePersistenceFailure {
            val active = jdbcTemplate.query(
                """
                SELECT id
                FROM sessions
                WHERE id = ? AND cohort_id = ? AND deleted_at IS NULL
                FOR UPDATE
                """.trimIndent(),
                { resultSet: ResultSet, _: Int -> resultSet.getLong("id") },
                sessionId.value,
                cohortId.value,
            ).singleOrNull()
                ?: return@translatePersistenceFailure DeleteSessionResult.NOT_FOUND

            val hasAttendance = jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1 FROM session_attendance_code_states WHERE session_id = ? AND cohort_id = ?
                ) OR EXISTS (
                    SELECT 1 FROM attendance_records WHERE session_id = ? AND cohort_id = ?
                ) OR EXISTS (
                    SELECT 1 FROM attendance_reports WHERE target_session_id = ? AND cohort_id = ?
                )
                """.trimIndent(),
                Boolean::class.java,
                active,
                cohortId.value,
                active,
                cohortId.value,
                active,
                cohortId.value,
            ) ?: false
            if (hasAttendance) return@translatePersistenceFailure DeleteSessionResult.CONFLICT

            jdbcTemplate.update(
                "UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                sessionId.value,
            )
            DeleteSessionResult.DELETED
        }

    private companion object {
        val sessionRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
            SessionRecord(
                session = CohortSession(
                    id = SessionId(resultSet.getLong("id")),
                    cohortId = CohortId(resultSet.getLong("cohort_id")),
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

private inline fun <T> translatePersistenceFailure(block: () -> T): T = try {
    block()
} catch (exception: DataAccessException) {
    throw SessionPersistenceException(exception)
}
