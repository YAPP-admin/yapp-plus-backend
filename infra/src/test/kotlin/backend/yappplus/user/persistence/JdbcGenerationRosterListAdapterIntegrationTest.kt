package backend.yappplus.user.persistence

import backend.yappplus.user.GenerationId
import backend.yappplus.user.application.GenerationRosterListPort
import backend.yappplus.user.application.GenerationRosterNotFoundException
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
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@SpringBootTest(
    classes = [JdbcGenerationRosterListAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class JdbcGenerationRosterListAdapterIntegrationTest @Autowired constructor(
    private val port: GenerationRosterListPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("두 기수에 사용 가능·매칭·취소·비식별화 명단이 있는 상태") {
        val generationId = requireNotNull(jdbc.queryForObject(
            """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
               VALUES (9961, '9961기', ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, LocalDate.of(1830, 1, 1), LocalDate.of(1830, 12, 31),
        ))
        val otherGenerationId = requireNotNull(jdbc.queryForObject(
            """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
               VALUES (9962, '9962기', ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, LocalDate.of(1831, 1, 1), LocalDate.of(1831, 12, 31),
        ))
        val staffId = requireNotNull(jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES ('roster-list-infra', crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java,
        ))
        val createdAt = Timestamp.from(Instant.parse("2026-11-01T10:00:00.123456Z"))
        fun insert(targetGenerationId: Long, name: String?, phone: String?, status: String, role: String?): Long =
            requireNotNull(jdbc.queryForObject(
                """INSERT INTO generation_roster_entries
                   (generation_id, name, phone_number, position, roster_role, status,
                    registered_by_staff_id, matched_at, cancelled_at, created_at, updated_at)
                   VALUES (?, ?, ?, NULL, ?, ?, ?,
                    CASE WHEN ? = 'MATCHED' THEN CURRENT_TIMESTAMP ELSE NULL END,
                    CASE WHEN ? = 'CANCELLED' THEN CURRENT_TIMESTAMP ELSE NULL END, ?, ?) RETURNING id""".trimIndent(),
                Long::class.java, targetGenerationId, name, phone, role, status, staffId, status, status, createdAt, createdAt,
            ))

        val available = insert(generationId, "기존 명단", "+821011111111", "AVAILABLE", null)
        val newer = insert(generationId, "신규 명단", "+821011111115", "AVAILABLE", "PLAYER")
        jdbc.update("UPDATE generation_roster_entries SET created_at = created_at + INTERVAL '1 microsecond' WHERE id = ?", newer)
        insert(generationId, "매칭 명단", "+821011111112", "MATCHED", "PLAYER")
        insert(generationId, "취소 명단", "+821011111113", "CANCELLED", "PLAYER")
        insert(generationId, null, null, "AVAILABLE", null)
        insert(otherGenerationId, "다른 기수", "+821011111114", "AVAILABLE", "PLAYER")

        `when`("대상 기수의 사용 가능한 명단을 조회하면") {
            then("레거시 nullable 값을 유지하고 나머지 명단은 제외한다") {
                val items = port.findAvailable(GenerationId(generationId), null, 21).map { it.item }
                items.map { it.rosterEntryId } shouldBe listOf(newer, available)
                items.last().position shouldBe null
                items.last().role shouldBe null
                items.last().phoneNumber shouldBe "+821011111111"
            }
        }

        `when`("오래된 명단을 정정하면") {
            then("원래 등록 시각 순서가 유지된다") {
                jdbc.update("UPDATE generation_roster_entries SET name = '수정된 명단', updated_at = CURRENT_TIMESTAMP WHERE id = ?", available)
                port.findAvailable(GenerationId(generationId), null, 21).map { it.item.rosterEntryId } shouldBe
                    listOf(newer, available)
            }
        }

        `when`("없는 기수를 조회하면") {
            then("없는 기수 오류를 반환한다") {
                shouldThrow<GenerationRosterNotFoundException> {
                    port.findAvailable(GenerationId(999999999), null, 21)
                }
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(JdbcGenerationRosterListAdapter::class)
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}
