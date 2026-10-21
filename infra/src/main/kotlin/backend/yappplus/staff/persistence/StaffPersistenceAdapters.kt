package backend.yappplus.staff.persistence

import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.persistence.sha256
import backend.yappplus.staff.Staff
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffLoginId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.staff.application.StaffCredentialPort
import backend.yappplus.staff.application.StaffSessionPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Repository
internal class PostgresStaffCredentialAdapter(
    private val jdbcTemplate: JdbcTemplate,
) : StaffCredentialPort {
    @Transactional
    override fun authenticate(loginId: StaffLoginId, password: String): Staff? =
        jdbcTemplate.query(
            """
            WITH candidate AS MATERIALIZED (
                SELECT id, login_id, password_hash, display_name
                FROM staff
                WHERE login_id = ?
                FOR UPDATE
            ), checked AS (
                SELECT id, login_id, display_name,
                       crypt(?, COALESCE(password_hash, gen_salt('bf', 12))) = COALESCE(password_hash, '') AS matched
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
}

@Repository
internal class JpaStaffSessionAdapter(
    private val repository: StaffSessionJpaRepository,
    private val tokenGenerator: RandomTokenGenerator,
) : StaffSessionPort, StaffAccessTokenAuthenticationPort {
    @Transactional
    override fun issue(staffId: StaffId, now: Instant): String {
        val accessToken = tokenGenerator.generate()
        repository.save(
            StaffSessionJpaEntity(
                sessionId = UUID.randomUUID(),
                staffId = staffId.value,
                accessTokenHash = sha256(accessToken),
                createdAt = now,
            ),
        )
        return accessToken
    }

    @Transactional
    override fun revoke(accessToken: String) {
        repository.deleteByAccessTokenHash(sha256(accessToken))
    }

    @Transactional(readOnly = true)
    override fun authenticate(accessToken: String): StaffId? =
        repository.findByAccessTokenHash(sha256(accessToken))?.let { StaffId(it.staffId) }
}
