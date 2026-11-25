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
import backend.yappplus.session.application.UpdateSessionResult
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
                    generation_id, name, session_type, starts_at, ends_at, location_name, location_url,
                    location_road_address, location_latitude, location_longitude, location_detail_address
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """.trimIndent(),
                Long::class.java,
                session.generationId.value,
                session.name,
                session.type.name,
                Timestamp.from(session.startsAt),
                Timestamp.from(session.endsAt),
                session.location?.name,
                session.location?.url,
                session.location?.roadAddress,
                session.location?.latitude,
                session.location?.longitude,
                session.location?.detailAddress,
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

    override fun update(session: GenerationSession): UpdateSessionResult = translatePersistenceFailure {
        val id = requireNotNull(session.id).value
        val stored = jdbcTemplate.query(
            """
            SELECT name, session_type, starts_at, ends_at, location_name, location_url,
                   location_road_address, location_latitude, location_longitude, location_detail_address,
                   attendance_closed_at
            FROM sessions
            WHERE id = ? AND generation_id = ? AND deleted_at IS NULL
            FOR UPDATE
            """.trimIndent(),
            { rs: ResultSet, _: Int ->
                StoredSession(
                    name = rs.getString("name"),
                    type = SessionType.valueOf(rs.getString("session_type")),
                    startsAt = rs.getTimestamp("starts_at").toInstant(),
                    endsAt = rs.getTimestamp("ends_at").toInstant(),
                    locationName = rs.getString("location_name"),
                    locationUrl = rs.getString("location_url"),
                    locationRoadAddress = rs.getString("location_road_address"),
                    locationLatitude = rs.getBigDecimal("location_latitude"),
                    locationLongitude = rs.getBigDecimal("location_longitude"),
                    locationDetailAddress = rs.getString("location_detail_address"),
                    attendanceClosed = rs.getTimestamp("attendance_closed_at") != null,
                )
            },
            id,
            session.generationId.value,
        ).singleOrNull() ?: return@translatePersistenceFailure UpdateSessionResult.NOT_FOUND

        val timeChanged = stored.startsAt != session.startsAt || stored.endsAt != session.endsAt
        val typeChanged = stored.type != session.type
        val nameChanged = stored.name != session.name
        val locationChanged = stored.locationName != session.location?.name ||
            stored.locationRoadAddress != session.location?.roadAddress ||
            stored.locationLatitude != session.location?.latitude ||
            stored.locationLongitude != session.location?.longitude ||
            stored.locationDetailAddress != session.location?.detailAddress
        if (!timeChanged && !typeChanged && !nameChanged && !locationChanged) {
            return@translatePersistenceFailure UpdateSessionResult.UPDATED
        }
        if ((timeChanged || typeChanged) && (stored.attendanceClosed || hasProtectedAttendance(id))) {
            return@translatePersistenceFailure UpdateSessionResult.CONFLICT
        }
        if (typeChanged && hasAttendanceCode(id)) {
            return@translatePersistenceFailure UpdateSessionResult.CONFLICT
        }

        try {
            jdbcTemplate.update(
                """
                UPDATE sessions
                SET name = ?, session_type = ?, starts_at = ?, ends_at = ?,
                    location_name = ?, location_url = ?, location_road_address = ?,
                    location_latitude = ?, location_longitude = ?, location_detail_address = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND generation_id = ? AND deleted_at IS NULL
                """.trimIndent(),
                session.name,
                session.type.name,
                Timestamp.from(session.startsAt),
                Timestamp.from(session.endsAt),
                session.location?.name,
                stored.locationUrl.takeIf { stored.locationName == session.location?.name && !typeChanged },
                session.location?.roadAddress,
                session.location?.latitude,
                session.location?.longitude,
                session.location?.detailAddress,
                id,
                session.generationId.value,
            )
        } catch (exception: DataIntegrityViolationException) {
            if (exception.isSaturdaySessionConflict()) {
                throw SessionDateConflictException(session.generationId, session.startsAt.atZone(SESSION_ZONE).toLocalDate())
            }
            throw exception
        }
        UpdateSessionResult.UPDATED
    }

    private fun hasAttendanceCode(sessionId: Long): Boolean = jdbcTemplate.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM session_attendance_code_states WHERE session_id = ?)",
        Boolean::class.java,
        sessionId,
    ) == true

    private fun hasProtectedAttendance(sessionId: Long): Boolean = jdbcTemplate.queryForObject(
        """
        SELECT EXISTS (
            SELECT 1 FROM attendance_records ar
            WHERE ar.session_id = ? AND (
                ar.presence_status <> 'UNDECIDED' OR ar.checked_in_at IS NOT NULL
                OR ar.early_leave_at IS NOT NULL OR ar.staff_override_status IS NOT NULL
                OR ar.badge_verified_at IS NOT NULL OR ar.score_delta IS NOT NULL
                OR ar.close_generated_at IS NOT NULL
            )
        ) OR EXISTS (
            SELECT 1 FROM attendance_record_histories h
            JOIN attendance_records ar ON ar.id = h.attendance_record_id
            WHERE ar.session_id = ?
        ) OR EXISTS (
            SELECT 1 FROM attendance_reports WHERE target_session_id = ?
        ) OR EXISTS (
            SELECT 1 FROM attendance_report_histories WHERE target_session_id = ?
        ) OR EXISTS (
            SELECT 1 FROM attendance_report_submissions WHERE session_id = ?
        ) OR EXISTS (
            SELECT 1 FROM team_attendance_photos WHERE session_id = ?
        )
        """.trimIndent(),
        Boolean::class.java,
        sessionId, sessionId, sessionId, sessionId, sessionId, sessionId,
    ) == true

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
                   s.location_road_address,
                   s.location_latitude,
                   s.location_longitude,
                   s.location_detail_address,
                   s.attendance_closed_at,
                   (code_state.session_id IS NOT NULL) AS attendance_code_issued,
                   (COUNT(attendance.id) FILTER (WHERE attendance.presence_status <> 'UNDECIDED') > 0) AS has_processed_attendance,
                   COUNT(attendance.id)::int AS total_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'PRESENT')::int AS present_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'ABSENT')::int AS absent_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status = 'UNDECIDED')::int AS undecided_count,
                   COUNT(attendance.id) FILTER (WHERE attendance.presence_status IN ('LATE_ONE_HOUR', 'LATE_THREE_HOUR'))::int AS late_count,
                   (SELECT COUNT(DISTINCT report.membership_id)::int
                    FROM attendance_report_submissions report
                    WHERE report.session_id = s.id AND report.generation_id = s.generation_id) AS report_count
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
                     s.location_name, s.location_url, s.location_road_address,
                     s.location_latitude, s.location_longitude, s.location_detail_address, s.attendance_closed_at,
                     code_state.session_id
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
                    attendanceClosedAt = resultSet.getTimestamp("attendance_closed_at")?.toInstant(),
                    location = resultSet.getString("location_name")?.let {
                        SessionLocation(
                            name = it,
                            url = resultSet.getString("location_url"),
                            roadAddress = resultSet.getString("location_road_address"),
                            latitude = resultSet.getBigDecimal("location_latitude"),
                            longitude = resultSet.getBigDecimal("location_longitude"),
                            detailAddress = resultSet.getString("location_detail_address"),
                        )
                    },
                ),
                attendanceCodeIssued = resultSet.getBoolean("attendance_code_issued"),
                hasProcessedAttendance = resultSet.getBoolean("has_processed_attendance"),
                totalCount = resultSet.getInt("total_count"),
                presentCount = resultSet.getInt("present_count"),
                absentCount = resultSet.getInt("absent_count"),
                undecidedCount = resultSet.getInt("undecided_count"),
                lateCount = resultSet.getInt("late_count"),
                reportCount = resultSet.getInt("report_count"),
            )
        }
    }

    private data class StoredSession(
        val name: String,
        val type: SessionType,
        val startsAt: java.time.Instant,
        val endsAt: java.time.Instant,
        val locationName: String?,
        val locationUrl: String?,
        val locationRoadAddress: String?,
        val locationLatitude: java.math.BigDecimal?,
        val locationLongitude: java.math.BigDecimal?,
        val locationDetailAddress: String?,
        val attendanceClosed: Boolean,
    )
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
