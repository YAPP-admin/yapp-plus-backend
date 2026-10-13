package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.session.CohortSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.CohortId
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import org.springframework.context.annotation.Profile
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant

@Repository
@Profile("db")
internal class PostgresAttendanceCommandAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : AttendanceCommandPort {
    override fun findSessionForUpdate(sessionId: SessionId): CohortSession? =
        findSessionWithLock(sessionId, "FOR UPDATE")

    override fun findSessionForShare(sessionId: SessionId): CohortSession? =
        findSessionWithLock(sessionId, "FOR SHARE")

    override fun findMembershipForShare(membershipId: MembershipId): Membership? = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id, user_id, cohort_id, joined_as, status, is_admin,
                   joined_at, status_changed_at, withdrawn_at
            FROM memberships
            WHERE id = ?
            FOR SHARE
            """.trimIndent(),
            membershipRowMapper,
            membershipId.value,
        ).singleOrNull()
    }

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
                    cohort_id,
                    current_code,
                    revision,
                    first_issued_at,
                    last_issued_at,
                    last_issued_by_membership_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                state.sessionId.value,
                state.cohortId.value,
                state.currentCode.value,
                state.revision,
                Timestamp.from(state.firstIssuedAt),
                Timestamp.from(state.lastIssuedAt),
                state.lastIssuedByMembershipId.value,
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
                last_issued_by_membership_id = ?,
                updated_at = CURRENT_TIMESTAMP
            WHERE session_id = ?
              AND revision = ?
            """.trimIndent(),
            state.currentCode.value,
            state.revision,
            Timestamp.from(state.lastIssuedAt),
            state.lastIssuedByMembershipId.value,
            state.sessionId.value,
            expectedRevision,
        ) == 1
    }

    override fun createPlayerAttendanceSnapshot(session: CohortSession): Int = translatePersistenceFailure {
        jdbcTemplate.update(
            """
            WITH target_memberships AS MATERIALIZED (
                SELECT id, cohort_id
                FROM memberships
                WHERE cohort_id = ?
                  AND status = 'PLAYER'
                FOR SHARE
            )
            INSERT INTO attendance_records (cohort_id, session_id, membership_id)
            SELECT cohort_id, ?, id
            FROM target_memberships
            """.trimIndent(),
            session.cohortId.value,
            requireNotNull(session.id).value,
        )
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

    private fun findSessionWithLock(
        sessionId: SessionId,
        lockingClause: String,
    ): CohortSession? = translatePersistenceFailure {
        jdbcTemplate.query(
            """
            SELECT id, cohort_id, name, session_type, starts_at, ends_at, location_name, location_url
            FROM sessions
            WHERE id = ?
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
            SELECT session_id, cohort_id, current_code, revision,
                   first_issued_at, last_issued_at, last_issued_by_membership_id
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
            CohortSession(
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
            )
        }

        val membershipRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
            Membership(
                id = MembershipId(resultSet.getLong("id")),
                userId = UserId(resultSet.getLong("user_id")),
                cohortId = CohortId(resultSet.getLong("cohort_id")),
                joinedAs = MembershipEntryRole.valueOf(resultSet.getString("joined_as")),
                status = MembershipStatus.valueOf(resultSet.getString("status")),
                isAdmin = resultSet.getBoolean("is_admin"),
                joinedAt = resultSet.getTimestamp("joined_at").toInstant(),
                statusChangedAt = resultSet.getTimestamp("status_changed_at").toInstant(),
                withdrawnAt = resultSet.getTimestamp("withdrawn_at")?.toInstant(),
            )
        }

        val codeStateRowMapper = RowMapper { resultSet: ResultSet, _: Int ->
            SessionAttendanceCodeState(
                sessionId = SessionId(resultSet.getLong("session_id")),
                cohortId = CohortId(resultSet.getLong("cohort_id")),
                currentCode = AttendanceCode(resultSet.getInt("current_code")),
                revision = resultSet.getLong("revision"),
                firstIssuedAt = resultSet.getTimestamp("first_issued_at").toInstant(),
                lastIssuedAt = resultSet.getTimestamp("last_issued_at").toInstant(),
                lastIssuedByMembershipId = MembershipId(resultSet.getLong("last_issued_by_membership_id")),
            )
        }
    }
}

private inline fun <T> translatePersistenceFailure(block: () -> T): T = try {
    block()
} catch (exception: DataAccessException) {
    throw AttendancePersistenceException(exception)
}
