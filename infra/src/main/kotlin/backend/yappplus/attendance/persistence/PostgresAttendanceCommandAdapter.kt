package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresAttendanceCommandAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : AttendanceCommandPort {
    override fun currentInstant(): Instant =
        requireNotNull(jdbcTemplate.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)).toInstant()

    override fun findSessionForUpdate(sessionId: SessionId): GenerationSession? =
        findSessionWithLock(sessionId, "FOR UPDATE")

    override fun findSessionForShare(sessionId: SessionId): GenerationSession? =
        findSessionWithLock(sessionId, "FOR SHARE")

    override fun findCodeStateForUpdate(sessionId: SessionId): SessionAttendanceCodeState? =
        findCodeStateWithLock(sessionId, "FOR UPDATE")

    override fun findCodeStateForShare(sessionId: SessionId): SessionAttendanceCodeState? =
        findCodeStateWithLock(sessionId, "FOR SHARE")

    override fun insertCodeState(state: SessionAttendanceCodeState) {
        translatePersistenceFailure {
            jdbcTemplate.update(
                """
                INSERT INTO session_attendance_code_states (
                    session_id,
                    generation_id,
                    current_code,
                    revision,
                    first_issued_at,
                    last_issued_at,
                    last_issued_by_staff_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                state.sessionId.value,
                state.generationId.value,
                state.currentCode.value,
                state.revision,
                Timestamp.from(state.firstIssuedAt),
                Timestamp.from(state.lastIssuedAt),
                state.lastIssuedByStaffId.value,
            )
        }
    }

    override fun updateCodeState(
        state: SessionAttendanceCodeState,
        expectedRevision: Long,
    ): Boolean = translatePersistenceFailure {
        jdbcTemplate.update(
            """
            UPDATE session_attendance_code_states
            SET current_code = ?,
                revision = ?,
                last_issued_at = ?,
                last_issued_by_staff_id = ?,
                updated_at = CURRENT_TIMESTAMP
            WHERE session_id = ?
              AND revision = ?
            """.trimIndent(),
            state.currentCode.value,
            state.revision,
            Timestamp.from(state.lastIssuedAt),
            state.lastIssuedByStaffId.value,
            state.sessionId.value,
            expectedRevision,
        ) == 1
    }

    override fun createPlayerAttendanceSnapshot(session: GenerationSession): Int = translatePersistenceFailure {
        requireNotNull(jdbcTemplate.queryForObject(
            """
            WITH target_memberships AS MATERIALIZED (
                SELECT id, generation_id
                FROM memberships
                WHERE generation_id = ?
                  AND status = 'PLAYER'
                FOR SHARE
            ), inserted AS (
                INSERT INTO attendance_records (generation_id, session_id, membership_id)
                SELECT generation_id, ?, id
                FROM target_memberships
                ON CONFLICT (session_id, membership_id) DO NOTHING
                RETURNING id
            )
            SELECT COUNT(*)::int FROM target_memberships
            """.trimIndent(),
            Int::class.java,
            session.generationId.value,
            requireNotNull(session.id).value,
        ))
    }

    override fun checkInIfUndecided(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
    ): Boolean = translatePersistenceFailure {
        jdbcTemplate.update(
            """
            UPDATE attendance_records
            SET presence_status = 'PRESENT',
                checked_in_at = ?,
                verification_method = 'CODE',
                updated_at = CURRENT_TIMESTAMP
            WHERE session_id = ?
              AND membership_id = ?
              AND presence_status = 'UNDECIDED'
            """.trimIndent(),
            Timestamp.from(checkedInAt),
            sessionId.value,
            membershipId.value,
        ) == 1
    }

    override fun findPlayerMembershipId(sessionId: SessionId, userId: UserId): MembershipId? = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT m.id
            FROM memberships m
            JOIN attendance_records ar ON ar.membership_id = m.id AND ar.session_id = ?
            WHERE m.user_id = ? AND m.status = 'PLAYER'
            """.trimIndent(),
            { rs, _ -> MembershipId(rs.getLong("id")) },
            sessionId.value,
            userId.value,
        ).singleOrNull()
    }

    override fun checkInIfUndecidedWithStatus(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
        status: AttendancePresenceStatus,
    ): Boolean = translatePersistenceFailure {
        jdbcTemplate.update(
            """
            UPDATE attendance_records
            SET presence_status = ?, checked_in_at = ?, verification_method = 'CODE', updated_at = CURRENT_TIMESTAMP
            WHERE session_id = ? AND membership_id = ? AND presence_status = 'UNDECIDED'
            """.trimIndent(),
            status.name,
            Timestamp.from(checkedInAt),
            sessionId.value,
            membershipId.value,
        ) == 1
    }

    private fun findSessionWithLock(
        sessionId: SessionId,
        lockingClause: String,
    ): GenerationSession? = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id, generation_id, name, session_type, starts_at, ends_at, location_name, location_url,
                   location_road_address, location_latitude, location_longitude, location_detail_address,
                   attendance_closed_at
            FROM sessions
            WHERE id = ?
              AND deleted_at IS NULL
            $lockingClause
            """.trimIndent(),
            sessionRowMapper,
            sessionId.value,
        ).singleOrNull()
    }

    private fun findCodeStateWithLock(
        sessionId: SessionId,
        lockingClause: String,
    ): SessionAttendanceCodeState? = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT session_id, generation_id, current_code, revision,
                   first_issued_at, last_issued_at, last_issued_by_staff_id
            FROM session_attendance_code_states
            WHERE session_id = ?
            $lockingClause
            """.trimIndent(),
            codeStateRowMapper,
            sessionId.value,
        ).singleOrNull()
    }

    private companion object {
        val sessionRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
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
                attendanceClosedAt = resultSet.getTimestamp("attendance_closed_at")?.toInstant(),
            )
        }

        val codeStateRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
            SessionAttendanceCodeState(
                sessionId = SessionId(resultSet.getLong("session_id")),
                generationId = GenerationId(resultSet.getLong("generation_id")),
                currentCode = AttendanceCode(resultSet.getInt("current_code")),
                revision = resultSet.getLong("revision"),
                firstIssuedAt = resultSet.getTimestamp("first_issued_at").toInstant(),
                lastIssuedAt = resultSet.getTimestamp("last_issued_at").toInstant(),
                lastIssuedByStaffId = StaffId(resultSet.getLong("last_issued_by_staff_id")),
            )
        }
    }
}

private inline fun <T> translatePersistenceFailure(block: () -> T): T = try {
    block()
} catch (exception: DataAccessException) {
    throw AttendancePersistenceException(exception)
}
