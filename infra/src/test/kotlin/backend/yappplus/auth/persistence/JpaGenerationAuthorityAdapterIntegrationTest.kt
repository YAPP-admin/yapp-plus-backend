package backend.yappplus.auth.persistence

import backend.yappplus.user.AuthorityPrincipalType
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationAuthorityScope
import backend.yappplus.user.GenerationAuthorizationRequest
import backend.yappplus.user.OidcProvider
import backend.yappplus.member.application.AdminAuthorization
import backend.yappplus.user.persistence.CohortJpaEntity
import backend.yappplus.user.persistence.GenerationAuthorityPolicyJpaEntity
import backend.yappplus.user.persistence.GenerationStaffJpaEntity
import backend.yappplus.user.persistence.UserJpaEntity
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import jakarta.persistence.EntityManager
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.sql.Timestamp

@SpringBootTest(
    classes = [JpaGenerationAuthorityAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class JpaGenerationAuthorityAdapterIntegrationTest @Autowired constructor(
    private val adapter: JpaGenerationAuthorityAdapter,
    private val jdbcTemplate: JdbcTemplate,
    private val entityManager: EntityManager,
) : FunSpec({
    val now = Instant.parse("2026-10-18T00:00:00Z")

    test("legacy ADMIN은 모든 request-scoped authority를 우회할 수 없다") {
        val legacyAdminId = jdbcTemplate.insertUser("legacy-admin", "+821010000101")
        jdbcTemplate.insertLegacyAdmin(legacyAdminId)
        val token = jdbcTemplate.insertSession(legacyAdminId, "legacy-admin-token", now)
        val targetGenerationId = jdbcTemplate.insertCohort(30, LocalDate.parse("2026-10-01"))

        GenerationAuthorityCode.entries
            .filterNot { it == GenerationAuthorityCode.SUPER_STAFF }
            .forEach { authority ->
                adapter.authorize(token, now, GenerationAuthorizationRequest(targetGenerationId, authority)) shouldBe
                    AdminAuthorization.Forbidden
                adapter.authorize(token, now, GenerationAuthorizationRequest(null, authority)) shouldBe
                    AdminAuthorization.Forbidden
            }
    }

    test("일반 STAFF는 OWN 전체 권한과 PREVIOUS 일반 조회만 허용한다") {
        val staffUserId = jdbcTemplate.insertUser("generation-staff", "+821010000102")
        val ownGenerationId = jdbcTemplate.insertCohort(30, LocalDate.parse("2026-10-01"))
        val previousGenerationId = jdbcTemplate.insertCohort(29, LocalDate.parse("2026-04-01"))
        jdbcTemplate.insertGenerationStaff(staffUserId, ownGenerationId, now)
        val token = jdbcTemplate.insertSession(staffUserId, "generation-staff-token", now)

        listOf(
            GenerationAuthorityCode.GENERATION_READ,
            GenerationAuthorityCode.GENERATION_SENSITIVE_READ,
            GenerationAuthorityCode.GENERATION_WRITE,
        ).forEach { authority ->
            adapter.authorize(token, now, GenerationAuthorizationRequest(ownGenerationId, authority)) shouldBe
                AdminAuthorization.Authorized(staffUserId)
        }
        adapter.authorize(
            token,
            now,
            GenerationAuthorizationRequest(previousGenerationId, GenerationAuthorityCode.GENERATION_READ),
        ) shouldBe AdminAuthorization.Authorized(staffUserId)
        listOf(
            GenerationAuthorityCode.GENERATION_SENSITIVE_READ,
            GenerationAuthorityCode.GENERATION_WRITE,
            GenerationAuthorityCode.STAFF_MANAGE,
        ).forEach { authority ->
            adapter.authorize(token, now, GenerationAuthorizationRequest(previousGenerationId, authority)) shouldBe
                AdminAuthorization.Forbidden
        }
    }

    test("SUPER_STAFF는 ANY 정책이 비활성화되면 즉시 거부된다") {
        val superStaffId = jdbcTemplate.insertUser("super-staff", "+821010000103")
        jdbcTemplate.insertGlobalAuthority(superStaffId, now)
        val targetGenerationId = jdbcTemplate.insertCohort(31, LocalDate.parse("2027-01-01"))
        val token = jdbcTemplate.insertSession(superStaffId, "super-staff-token", now)

        adapter.authorize(
            token,
            now,
            GenerationAuthorizationRequest(targetGenerationId, GenerationAuthorityCode.GENERATION_WRITE),
        ) shouldBe AdminAuthorization.Authorized(superStaffId)

        jdbcTemplate.update(
            "UPDATE generation_authority_policies SET enabled = FALSE WHERE principal_type = ? AND generation_scope = ? AND authority = ?",
            AuthorityPrincipalType.SUPER_STAFF.name,
            GenerationAuthorityScope.ANY.name,
            GenerationAuthorityCode.GENERATION_WRITE.name,
        )
        entityManager.clear()

        adapter.authorize(
            token,
            now,
            GenerationAuthorizationRequest(targetGenerationId, GenerationAuthorityCode.GENERATION_WRITE),
        ) shouldBe AdminAuthorization.Forbidden
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [UserJpaEntity::class, AuthSessionJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [AuthSessionJpaRepository::class, backend.yappplus.user.persistence.UserJpaRepository::class])
    @Import(JpaGenerationAuthorityAdapter::class)
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun JdbcTemplate.insertUser(subject: String, phoneNumber: String): Long = queryForObject(
    """
    INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    subject,
    phoneNumber,
    OidcProvider.APPLE.name,
    subject,
)!!

private fun JdbcTemplate.insertLegacyAdmin(userId: Long) {
    update(
        """
        INSERT INTO members (user_id, review_status, role, reviewed_by_user_id, reviewed_at, created_at, updated_at)
        VALUES (?, 'APPROVED', 'ADMIN', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        """.trimIndent(),
        userId,
        userId,
        Timestamp.from(Instant.parse("2026-10-18T00:00:00Z")),
    )
}

private fun JdbcTemplate.insertSession(userId: Long, token: String, now: Instant): String {
    update(
        """
        INSERT INTO auth_sessions (
            session_id, user_id, access_token_hash, refresh_token_hash,
            access_expires_at, refresh_expires_at
        ) VALUES (?, ?, ?, ?, ?, ?)
        """.trimIndent(),
        UUID.randomUUID(),
        userId,
        sha256(token),
        sha256("refresh-$token"),
        Timestamp.from(now.plusSeconds(3600)),
        Timestamp.from(now.plusSeconds(7200)),
    )
    return token
}

private fun JdbcTemplate.insertCohort(number: Int, activityStartedAt: LocalDate): Long = queryForObject(
    """
    INSERT INTO cohorts (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
    activityStartedAt,
    activityStartedAt.plusMonths(5),
)!!

private fun JdbcTemplate.insertGenerationStaff(userId: Long, generationId: Long, grantedAt: Instant) {
    update(
        """
        INSERT INTO generation_staff (user_id, generation_id, granted_at, granted_by_user_id)
        VALUES (?, ?, ?, ?)
        """.trimIndent(),
        userId,
        generationId,
        Timestamp.from(grantedAt),
        userId,
    )
}

private fun JdbcTemplate.insertGlobalAuthority(userId: Long, grantedAt: Instant) {
    update(
        """
        INSERT INTO user_global_authorities (user_id, authority, granted_at, granted_by_user_id)
        VALUES (?, 'SUPER_STAFF', ?, ?)
        """.trimIndent(),
        userId,
        Timestamp.from(grantedAt),
        userId,
    )
}
