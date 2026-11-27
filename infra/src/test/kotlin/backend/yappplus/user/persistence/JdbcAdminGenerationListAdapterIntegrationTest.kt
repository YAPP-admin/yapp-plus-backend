package backend.yappplus.user.persistence

import backend.yappplus.user.application.AdminGenerationListPort
import backend.yappplus.user.application.AdminGenerationQueryFailedException
import io.kotest.assertions.throwables.shouldThrow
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@SpringBootTest(classes = [AdminGenerationListAdapterTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class JdbcAdminGenerationListAdapterIntegrationTest @Autowired constructor(
    private val port: AdminGenerationListPort,
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    val tx = TransactionTemplate(transactionManager)
    fun rollback(action: () -> Unit) = tx.executeWithoutResult { status ->
        try { action() } finally { status.setRollbackOnly() }
    }

    given("전체 기수를 조회하는 저장소") {
        then("기수가 없으면 빈 목록을 반환한다") {
            rollback { port.findAll() shouldBe emptyList() }
        }

        then("활동 여부나 생성 순서와 무관하게 기수 번호 내림차순으로 모두 반환한다") {
            rollback {
                val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
                val expectedIds = mutableMapOf<Int, Long>()
                listOf(30 to today.plusYears(1), 28 to today.minusYears(1), 29 to today).forEachIndexed { index, (number, date) ->
                    expectedIds[number] = jdbc.queryForObject(
                        "INSERT INTO generations(number, name, activity_started_at, activity_ended_at, created_at) VALUES (?, ?, ?, ?, ?) RETURNING id",
                        Long::class.java, number, "${number}기", date, date.plusDays(10),
                        Timestamp.from(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(index.toLong())),
                    )!!
                }
                val items = port.findAll()
                items.map { it.generationNumber } shouldBe listOf(30, 29, 28)
                items.map { it.generationId.value } shouldBe listOf(30, 29, 28).map { expectedIds.getValue(it) }
                items.map { it.generationName } shouldBe listOf("30기", "29기", "28기")
            }
        }

        then("SQL 오류를 application 조회 실패로 변환한다") {
            rollback {
                jdbc.execute("ALTER TABLE generations RENAME TO unavailable_generations")
                shouldThrow<AdminGenerationQueryFailedException> { port.findAll() }
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(JdbcAdminGenerationListAdapter::class)
internal class AdminGenerationListAdapterTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
