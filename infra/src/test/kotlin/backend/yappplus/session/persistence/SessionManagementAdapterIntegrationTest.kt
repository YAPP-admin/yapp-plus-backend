package backend.yappplus.session.persistence

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.DeleteSessionResult
import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionTransactionRunner
import backend.yappplus.user.GenerationId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant

@SpringBootTest(
    classes = [SessionManagementAdapterIntegrationTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
class SessionManagementAdapterIntegrationTest @Autowired constructor(
    private val port: SessionManagementPort,
    private val transactionRunner: SessionTransactionRunner,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    given("기수에 등록된 세션") {
        val generationId = insertGeneration(jdbcTemplate, 201)
        val sessionId = transactionRunner.required {
            port.insert(
                GenerationSession(
                    generationId = GenerationId(generationId),
                    name = "text 장소 세션",
                    type = SessionType.OFFLINE,
                    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
                    endsAt = Instant.parse("2026-10-17T09:00:00Z"),
                    location = SessionLocation("강남 모임 공간"),
                ),
            )
        }

        `when`("활성 세션을 조회하면") {
            val sessions = port.findActive(GenerationId(generationId))

            then("URL 없이 저장된 장소와 빈 출결 요약을 반환한다") {
                sessions.single().session.location.url shouldBe null
                sessions.single().attendanceStarted shouldBe false
                sessions.single().totalCount shouldBe 0
            }
        }

        `when`("세션을 soft delete하면") {
            val result = transactionRunner.required { port.delete(GenerationId(generationId), sessionId) }

            then("삭제 결과를 반환하고 활성 목록에서 제외한다") {
                result shouldBe DeleteSessionResult.DELETED
                port.findActive(GenerationId(generationId)) shouldBe emptyList()
                jdbcTemplate.queryForObject(
                    "SELECT deleted_at IS NOT NULL FROM sessions WHERE id = ?",
                    Boolean::class.java,
                    sessionId.value,
                ) shouldBe true
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(
    JdbcSessionManagementAdapter::class,
    SpringSessionTransactionRunner::class,
)
internal class SessionManagementAdapterIntegrationTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, DATE '2026-10-01', DATE '2027-03-31')
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
)!!
