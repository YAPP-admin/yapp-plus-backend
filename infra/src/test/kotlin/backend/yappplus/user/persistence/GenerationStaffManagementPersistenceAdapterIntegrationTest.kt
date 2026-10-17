package backend.yappplus.user.persistence

import backend.yappplus.member.application.GenerationStaffManagementPort
import backend.yappplus.member.application.GrantGenerationStaffCommand
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.user.OidcProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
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
import java.time.Instant

@SpringBootTest(
    classes = [GenerationStaffManagementPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class GenerationStaffManagementPersistenceAdapterIntegrationTest @Autowired constructor(
    private val port: GenerationStaffManagementPort,
    private val userRepository: UserJpaRepository,
    private val generationRepository: GenerationJpaRepository,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    given("회수된 기수별 STAFF 배정") {
        val firstGrantorId = saveUser(userRepository, "first-grantor", "+821010000001")
        val secondGrantorId = saveUser(userRepository, "second-grantor", "+821010000002")
        val staffUserId = saveUser(userRepository, "staff-subject", "+821010000003")
        val generationId = requireNotNull(
            generationRepository.save(
                GenerationJpaEntity(
                    number = 101,
                    name = "101기",
                    activityStartedAt = java.time.LocalDate.parse("2026-01-01"),
                    activityEndedAt = java.time.LocalDate.parse("2026-06-30"),
                ),
            ).id,
        )
        val firstGrantedAt = Instant.parse("2026-01-01T00:00:00Z")
        val firstRevokedAt = Instant.parse("2026-02-01T00:00:00Z")
        val secondGrantedAt = Instant.parse("2026-03-01T00:00:00Z")

        port.grant(GrantGenerationStaffCommand(staffUserId, generationId), firstGrantorId, firstGrantedAt)
        port.revoke(staffUserId, generationId, firstGrantorId, firstRevokedAt)

        `when`("같은 User와 기수에 STAFF를 다시 부여하면") {
            port.grant(GrantGenerationStaffCommand(staffUserId, generationId), secondGrantorId, secondGrantedAt)

            then("이전 부여·회수 감사정보를 보존하고 새 활성 배정을 추가한다") {
                val histories = jdbcTemplate.queryForList(
                    """
                    SELECT granted_at, granted_by_user_id, revoked_at, revoked_by_user_id
                    FROM generation_staff
                    WHERE user_id = ? AND generation_id = ?
                    ORDER BY granted_at
                    """.trimIndent(),
                    staffUserId,
                    generationId,
                )

                histories.size shouldBe 2
                histories[0]["granted_by_user_id"] shouldBe firstGrantorId
                histories[0]["revoked_by_user_id"] shouldBe firstGrantorId
                histories[0]["revoked_at"] shouldBe java.sql.Timestamp.from(firstRevokedAt)
                histories[1]["granted_by_user_id"] shouldBe secondGrantorId
                histories[1]["revoked_at"] shouldBe null
            }

            then("활성 배정이 있는 동안 중복 부여를 거부한다") {
                shouldThrow<MemberConflictException> {
                    port.grant(
                        GrantGenerationStaffCommand(staffUserId, generationId),
                        secondGrantorId,
                        secondGrantedAt.plusSeconds(1),
                    )
                }
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [UserJpaEntity::class, GenerationStaffJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [UserJpaRepository::class, GenerationStaffJpaRepository::class])
    @Import(GenerationStaffManagementPersistenceAdapter::class)
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun saveUser(repository: UserJpaRepository, subject: String, phoneNumber: String): Long = requireNotNull(
    repository.save(
        UserJpaEntity(
            name = "테스트 사용자",
            phoneNumber = phoneNumber,
            oidcProvider = OidcProvider.APPLE,
            oidcSubject = subject,
        ),
    ).id,
)
