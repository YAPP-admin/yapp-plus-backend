package backend.yappplus.session.persistence

import backend.yappplus.session.GenerationSession
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.CurrentWeekAttendanceSnapshot
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.CurrentGenerationSessionsQueryPort
import backend.yappplus.user.Generation
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@Repository
internal class JdbcCurrentWeekSessionQueryAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : CurrentWeekSessionQueryPort, CurrentGenerationSessionsQueryPort {
    override fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId> = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id
            FROM generations
            WHERE activity_started_at <= ?
              AND activity_ended_at >= ?
            ORDER BY id
            """.trimIndent(),
            { resultSet, _ -> GenerationId(resultSet.getLong("id")) },
            onDate,
            onDate,
        )
    }

    override fun findActiveSessions(
        generationId: GenerationId,
        startsAtInclusive: Instant,
        startsAtExclusive: Instant,
    ): List<GenerationSession> = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id, generation_id, name, session_type, starts_at, ends_at, location_name, location_url, attendance_closed_at,
                   location_road_address, location_latitude, location_longitude, location_detail_address
            FROM sessions
            WHERE generation_id = ?
              AND (starts_at >= ? OR ends_at > ?)
              AND starts_at < ?
              AND deleted_at IS NULL
            ORDER BY starts_at, id
            """.trimIndent(),
            { resultSet, _ ->
                GenerationSession(
                    id = SessionId(resultSet.getLong("id")),
                    generationId = GenerationId(resultSet.getLong("generation_id")),
                    name = resultSet.getString("name"),
                    type = SessionType.valueOf(resultSet.getString("session_type")),
                    startsAt = resultSet.getTimestamp("starts_at").toInstant(),
                    endsAt = resultSet.getTimestamp("ends_at").toInstant(),
                    attendanceClosedAt = resultSet.getTimestamp("attendance_closed_at")?.toInstant(),
                    location = resultSet.getString("location_name")?.let {
                        SessionLocation(it, resultSet.getString("location_url"),
                            resultSet.getString("location_road_address"), resultSet.getBigDecimal("location_latitude"),
                            resultSet.getBigDecimal("location_longitude"), resultSet.getString("location_detail_address"))
                    },
                )
            },
            generationId.value,
            Timestamp.from(startsAtInclusive),
            Timestamp.from(startsAtInclusive),
            Timestamp.from(startsAtExclusive),
        )
    }

    override fun findNextSession(generationId: GenerationId, notBefore: Instant): GenerationSession? =
        translatePersistenceFailure {
            jdbcTemplate.query(
                """
                SELECT id, generation_id, name, session_type, starts_at, ends_at, location_name, location_url, attendance_closed_at,
                       location_road_address, location_latitude, location_longitude, location_detail_address
                FROM sessions
                WHERE generation_id = ? AND starts_at >= ? AND deleted_at IS NULL
                ORDER BY starts_at, id
                LIMIT 1
                """.trimIndent(),
                { rs, _ ->
                    GenerationSession(
                        id = SessionId(rs.getLong("id")),
                        generationId = GenerationId(rs.getLong("generation_id")),
                        name = rs.getString("name"),
                        type = SessionType.valueOf(rs.getString("session_type")),
                        startsAt = rs.getTimestamp("starts_at").toInstant(),
                        endsAt = rs.getTimestamp("ends_at").toInstant(),
                        attendanceClosedAt = rs.getTimestamp("attendance_closed_at")?.toInstant(),
                        location = rs.getString("location_name")?.let {
                            SessionLocation(it, rs.getString("location_url"), rs.getString("location_road_address"),
                                rs.getBigDecimal("location_latitude"), rs.getBigDecimal("location_longitude"), rs.getString("location_detail_address"))
                        },
                    )
                }, generationId.value, Timestamp.from(notBefore),
            ).singleOrNull()
        }

    override fun findAttendance(
        userId: UserId,
        generationId: GenerationId,
        sessionId: SessionId,
    ): CurrentWeekAttendanceSnapshot = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT m.status, ar.checked_in_at IS NOT NULL AS checked_in, ar.staff_override_status,
                   ar.staff_override_status IS NULL AND EXISTS (
                       SELECT 1 FROM team_attendance_photos p
                       JOIN team_attendance_photo_members pm ON pm.photo_id = p.id
                       WHERE p.session_id = ? AND p.generation_id = m.generation_id
                         AND pm.membership_id = m.id AND pm.selected = TRUE
                         AND p.status = 'PENDING' AND p.deleted_at IS NULL
                   ) AS pending_team_approval
            FROM memberships m
            LEFT JOIN attendance_records ar
              ON ar.membership_id = m.id AND ar.generation_id = m.generation_id AND ar.session_id = ?
            WHERE m.user_id = ? AND m.generation_id = ?
            """.trimIndent(),
            { resultSet, _ -> CurrentWeekAttendanceSnapshot(
                MembershipStatus.valueOf(resultSet.getString("status")), resultSet.getBoolean("checked_in"),
                resultSet.getBoolean("pending_team_approval"),
                resultSet.getString("staff_override_status")?.let(AttendancePresenceStatus::valueOf),
            ) },
            sessionId.value, sessionId.value, userId.value, generationId.value,
        ).singleOrNull() ?: CurrentWeekAttendanceSnapshot(null, false)
    }

    override fun findActiveGenerations(onDate: LocalDate): List<Generation> = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id, number, name, activity_started_at, activity_ended_at
            FROM generations
            WHERE activity_started_at <= ? AND activity_ended_at >= ?
            ORDER BY id
            """.trimIndent(),
            { resultSet, _ ->
                Generation(
                    id = GenerationId(resultSet.getLong("id")),
                    number = resultSet.getInt("number"),
                    name = resultSet.getString("name"),
                    activityStartedAt = resultSet.getObject("activity_started_at", LocalDate::class.java),
                    activityEndedAt = resultSet.getObject("activity_ended_at", LocalDate::class.java),
                )
            },
            onDate,
            onDate,
        )
    }

    override fun findActiveSessions(generationId: GenerationId): List<GenerationSession> =
        translatePersistenceFailure {
            jdbcTemplate.query(
                """
                SELECT id, generation_id, name, session_type, starts_at, ends_at, location_name, location_url,
                       location_road_address, location_latitude, location_longitude, location_detail_address
                FROM sessions
                WHERE generation_id = ? AND deleted_at IS NULL
                ORDER BY starts_at, id
                """.trimIndent(),
                { resultSet, _ ->
                    GenerationSession(
                        id = SessionId(resultSet.getLong("id")),
                        generationId = GenerationId(resultSet.getLong("generation_id")),
                        name = resultSet.getString("name"),
                        type = SessionType.valueOf(resultSet.getString("session_type")),
                        startsAt = resultSet.getTimestamp("starts_at").toInstant(),
                        endsAt = resultSet.getTimestamp("ends_at").toInstant(),
                        location = resultSet.getString("location_name")?.let {
                            SessionLocation(it, resultSet.getString("location_url"),
                                resultSet.getString("location_road_address"), resultSet.getBigDecimal("location_latitude"),
                                resultSet.getBigDecimal("location_longitude"), resultSet.getString("location_detail_address"))
                        },
                    )
                },
                generationId.value,
            )
        }
}
