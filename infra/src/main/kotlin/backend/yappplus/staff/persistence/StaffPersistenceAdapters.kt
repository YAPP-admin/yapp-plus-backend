package backend.yappplus.staff.persistence

import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.staff.Staff
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffLoginId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.staff.application.StaffLoginPort
import backend.yappplus.staff.application.StaffLoginResult
import backend.yappplus.staff.application.StaffSessionPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Repository
internal class PostgresStaffLoginAdapter(
    private val jdbcTemplate: JdbcTemplate,
    private val tokenGenerator: RandomTokenGenerator,
) : StaffLoginPort {
    @Transactional
    override fun authenticateAndIssue(
        loginId: StaffLoginId,
        password: String,
        now: Instant,
    ): StaffLoginResult? {
        val pgcryptoSchema = checkNotNull(
            jdbcTemplate.query(
                """
                SELECT pg_catalog.quote_ident(n.nspname)
                FROM pg_catalog.pg_extension e
                JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace
                WHERE e.extname = 'pgcrypto'
                """.trimIndent(),
            ) { resultSet, _ -> resultSet.getString(1) }.singleOrNull(),
        ) { "The pgcrypto extension is required for Staff authentication." }
        val staff = jdbcTemplate.query(
            """
            WITH candidate AS MATERIALIZED (
                SELECT id, login_id, password_hash, display_name
                FROM staff
                WHERE login_id = ?
                FOR UPDATE
            ), checked AS (
                SELECT id, login_id, display_name,
                       ${pgcryptoSchema}.crypt(?, COALESCE(password_hash, ${pgcryptoSchema}.gen_salt('bf', 12))) = COALESCE(password_hash, '') AS matched
                FROM (
                    SELECT id, login_id, password_hash, display_name FROM candidate
                    UNION ALL
                    SELECT NULL::BIGINT, NULL::VARCHAR, NULL::VARCHAR, NULL::VARCHAR
                    WHERE NOT EXISTS (SELECT 1 FROM candidate)
                ) credential
            )
            SELECT id, login_id, display_name
            FROM checked
            WHERE matched
            """.trimIndent(),
            { resultSet, _ ->
                Staff(
                    id = StaffId(resultSet.getLong("id")),
                    loginId = StaffLoginId(resultSet.getString("login_id")),
                    displayName = resultSet.getString("display_name"),
                )
            },
            loginId.value,
            password,
        ).singleOrNull()
            ?: return null

        val staffId = requireNotNull(staff.id)
        val accessToken = tokenGenerator.generate()
        jdbcTemplate.update(
            """
            INSERT INTO staff_sessions (session_id, staff_id, access_token_hash, created_at)
            VALUES (?, ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(),
            staffId.value,
            sha256(accessToken),
            Timestamp.from(now),
        )
        return StaffLoginResult(staff, accessToken)
    }
}

@Repository
internal class JpaStaffSessionAdapter(
    private val repository: StaffSessionJpaRepository,
) : StaffSessionPort, StaffAccessTokenAuthenticationPort {
    @Transactional
    override fun revoke(accessToken: String) {
        repository.deleteByAccessTokenHash(sha256(accessToken))
    }

    @Transactional(readOnly = true)
    override fun authenticate(accessToken: String): StaffId? =
        repository.findByAccessTokenHash(sha256(accessToken))?.let { StaffId(it.staffId) }
}
