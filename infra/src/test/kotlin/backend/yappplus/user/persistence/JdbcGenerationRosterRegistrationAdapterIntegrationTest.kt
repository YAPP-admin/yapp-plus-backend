package backend.yappplus.user.persistence

import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.Position
import backend.yappplus.user.application.GenerationRosterAction
import backend.yappplus.user.application.GenerationRosterBatch
import backend.yappplus.user.application.GenerationRosterConflictException
import backend.yappplus.user.application.GenerationRosterRegistrationPort
import backend.yappplus.user.application.ValidatedGenerationRosterRow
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
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(
    classes = [JdbcGenerationRosterRegistrationAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class JdbcGenerationRosterRegistrationAdapterIntegrationTest @Autowired constructor(
    private val port: GenerationRosterRegistrationPort,
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({

    given("STAFF 명단 역할을 생성하고 기존 역할을 정정하는 요청") {
        then("명단과 행별 변경 전후 스냅샷에 STAFF를 저장한다") {
            val generationId = insertRosterGeneration(jdbc, 9911)
            val actorId = insertRosterStaff(jdbc, "roster-staff-status")
            port.register(batch(generationId, actorId, row("staff", "운영회원", "+821099441002", GenerationRosterRole.STAFF)))
            port.register(batch(generationId, actorId, row("staff", "운영회원", "+821099441002", GenerationRosterRole.OB)))
            jdbc.queryForObject("SELECT count(*) FROM generation_roster_registration_rows r JOIN generation_roster_registrations b ON b.id=r.registration_id WHERE b.generation_id=? AND r.before_role='STAFF' AND r.after_role='OB'", Int::class.java, generationId) shouldBe 1
        }
    }
    given("새 기수 명단 한 행") {
        `when`("같은 전화번호를 다시 등록하면") {
            then("생성·갱신·변경 없음이 각각 기록된다") {
                val generationId = insertRosterGeneration(jdbc, 9901)
                val actorId = insertRosterStaff(jdbc, "roster-actor-1")
                val first = port.register(batch(generationId, actorId, row("row-1", "홍길동", "+821012345678")))
                val second = port.register(batch(generationId, actorId, row("row-2", "수정 이름", "+821012345678", GenerationRosterRole.DEFERRED)))
                val third = port.register(batch(generationId, actorId, row("row-3", "수정 이름", "+821012345678", GenerationRosterRole.DEFERRED)))

                first.rows.single().action shouldBe GenerationRosterAction.CREATED
                second.rows.single().action shouldBe GenerationRosterAction.UPDATED
                third.rows.single().action shouldBe GenerationRosterAction.UNCHANGED
                jdbc.queryForObject("SELECT COUNT(*) FROM generation_roster_entries WHERE generation_id = ?", Int::class.java, generationId) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM generation_roster_registration_rows WHERE roster_entry_id = ?", Int::class.java, first.rows.single().rosterEntryId) shouldBe 3
                jdbc.queryForObject(
                    "SELECT before_name FROM generation_roster_registration_rows WHERE registration_id = ?",
                    String::class.java, second.registrationId,
                ) shouldBe "홍길동"
                jdbc.queryForObject(
                    "SELECT after_role FROM generation_roster_registration_rows WHERE registration_id = ?",
                    String::class.java, second.registrationId,
                ) shouldBe "DEFERRED"
            }
        }
    }

    given("이미 매칭된 명단과 새 행을 포함한 요청") {
        `when`("일괄 등록을 시도하면") {
            then("전체 요청을 거절하고 새 행과 배치 이력을 남기지 않는다") {
                val generationId = insertRosterGeneration(jdbc, 9902)
                val actorId = insertRosterStaff(jdbc, "roster-actor-2")
                val existing = port.register(batch(generationId, actorId, row("old", "기존 이름", "+821012345679")))
                jdbc.update(
                    "UPDATE generation_roster_entries SET status = 'MATCHED', matched_at = CURRENT_TIMESTAMP WHERE id = ?",
                    existing.rows.single().rosterEntryId,
                )

                shouldThrow<GenerationRosterConflictException> {
                    port.register(batch(
                        generationId, actorId,
                        row("new", "새 이름", "+821012345680"),
                        row("matched", "기존 이름", "+821012345679"),
                    ))
                }

                jdbc.queryForObject("SELECT COUNT(*) FROM generation_roster_entries WHERE generation_id = ?", Int::class.java, generationId) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ?", Int::class.java, generationId) shouldBe 1
            }
        }
    }

    given("등록·정정 이력이 있는 명단") {
        `when`("계정 탈퇴 경계가 연결 명단의 개인정보를 비식별화하면") {
            then("모든 행 이력의 before/after 이름과 전화번호도 비식별화된다") {
                val generationId = insertRosterGeneration(jdbc, 9903)
                val actorId = insertRosterStaff(jdbc, "roster-actor-3")
                val created = port.register(batch(generationId, actorId, row("first", "첫 이름", "+821012345681")))
                port.register(batch(generationId, actorId, row("second", "수정 이름", "+821012345681")))

                // V30 already does this in the integrated schema; this keeps the isolated branch testable.
                jdbc.execute("ALTER TABLE generation_roster_entries ALTER COLUMN name DROP NOT NULL")
                jdbc.execute("ALTER TABLE generation_roster_entries ALTER COLUMN phone_number DROP NOT NULL")
                jdbc.update(
                    "UPDATE generation_roster_entries SET name = NULL, phone_number = NULL WHERE id = ?",
                    created.rows.single().rosterEntryId,
                )

                jdbc.queryForObject(
                    """SELECT COUNT(*) FROM generation_roster_registration_rows
                       WHERE roster_entry_id = ? AND (before_name IS NOT NULL OR before_phone_number IS NOT NULL
                           OR after_name IS NOT NULL OR after_phone_number IS NOT NULL)""".trimIndent(),
                    Int::class.java, created.rows.single().rosterEntryId,
                ) shouldBe 0
            }
        }
    }

    given("한 요청에 최대 1,000행이 있는 명단") {
        `when`("일괄 등록하면") {
            then("모든 행과 행별 감사 이력을 남긴다") {
                val generationId = insertRosterGeneration(jdbc, 9904)
                val actorId = insertRosterStaff(jdbc, "roster-actor-4")
                val rows = (0 until 1000).map { index ->
                    row("row-$index", "회원 $index", "+8210${index.toString().padStart(8, '0')}")
                }

                val result = port.register(GenerationRosterBatch(GenerationId(generationId), StaffId(actorId), rows))

                result.createdCount shouldBe 1000
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registration_rows WHERE registration_id = ?",
                    Int::class.java, result.registrationId,
                ) shouldBe 1000
            }
        }
    }

    given("서로 반대 순서로 두 명단을 정정하는 동시 요청") {
        `when`("같은 두 행을 동시에 갱신하면") {
            then("교착 없이 두 배치가 완료되고 최종 이름은 한 배치의 값으로 일치한다") {
                val generationId = insertRosterGeneration(jdbc, 9905)
                val actorId = insertRosterStaff(jdbc, "roster-actor-5")
                port.register(batch(
                    generationId, actorId,
                    row("initial-1", "초기 1", "+821012345682"),
                    row("initial-2", "초기 2", "+821012345683"),
                ))
                val start = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val first = executor.submit(Callable {
                        start.await()
                        port.register(batch(
                            generationId, actorId,
                            row("a-1", "A-1", "+821012345682"),
                            row("a-2", "A-2", "+821012345683"),
                        ))
                    })
                    val second = executor.submit(Callable {
                        start.await()
                        port.register(batch(
                            generationId, actorId,
                            row("b-2", "B-2", "+821012345683"),
                            row("b-1", "B-1", "+821012345682"),
                        ))
                    })
                    start.countDown()
                    first.get(15, TimeUnit.SECONDS).updatedCount shouldBe 2
                    second.get(15, TimeUnit.SECONDS).updatedCount shouldBe 2
                } finally {
                    executor.shutdownNow()
                }
                val names = jdbc.queryForList(
                    "SELECT name FROM generation_roster_entries WHERE generation_id = ? ORDER BY phone_number",
                    String::class.java, generationId,
                )
                (names == listOf("A-1", "A-2") || names == listOf("B-1", "B-2")) shouldBe true
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ?",
                    Int::class.java, generationId,
                ) shouldBe 3
            }
        }
    }

    given("동일한 새 전화번호를 두 트랜잭션이 삽입하는 경합") {
        `when`("첫 삽입이 커밋되기 전에 다른 등록 요청이 삽입을 시도하면") {
            then("뒤 요청은 409 충돌로 실패하고 배치·행 이력을 남기지 않는다") {
                val generationId = insertRosterGeneration(jdbc, 9906)
                val actorId = insertRosterStaff(jdbc, "roster-actor-6")
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val future = TransactionTemplate(transactionManager).execute {
                        jdbc.update(
                            """INSERT INTO generation_roster_entries
                               (generation_id, name, phone_number, position, roster_role, status, registered_by_staff_id)
                               VALUES (?, '첫 삽입', '+821012345684', 'SERVER', 'PLAYER', 'AVAILABLE', ?)""".trimIndent(),
                            generationId, actorId,
                        )
                        val attempted = CountDownLatch(1)
                        val pending = executor.submit(Callable {
                            attempted.countDown()
                            runCatching {
                                port.register(batch(generationId, actorId, row("race", "뒤 요청", "+821012345684")))
                            }.exceptionOrNull()
                        })
                        attempted.await(5, TimeUnit.SECONDS) shouldBe true
                        var blocked = false
                        repeat(100) {
                            val waiting = jdbc.queryForObject(
                                "SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'",
                                Int::class.java,
                            ) ?: 0
                            if (waiting > 0) blocked = true
                            if (!blocked) Thread.sleep(20)
                        }
                        blocked shouldBe true
                        pending
                    }
                    val failure = future!!.get(10, TimeUnit.SECONDS)
                    failure?.javaClass shouldBe GenerationRosterConflictException::class.java
                    failure?.cause?.message?.contains("uk_generation_roster_entries_generation_phone") shouldBe true
                } finally {
                    executor.shutdownNow()
                }
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ?",
                    Int::class.java, generationId,
                ) shouldBe 0
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(JdbcGenerationRosterRegistrationAdapter::class)
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun row(id: String, name: String, phone: String, role: GenerationRosterRole = GenerationRosterRole.PLAYER) =
    ValidatedGenerationRosterRow(id, name, PhoneNumber(phone), Position.SERVER, role)

private fun batch(generationId: Long, actorId: Long, vararg rows: ValidatedGenerationRosterRow) =
    GenerationRosterBatch(GenerationId(generationId), StaffId(actorId), rows.toList())

private fun insertRosterStaff(jdbc: JdbcTemplate, loginId: String): Long = requireNotNull(jdbc.queryForObject(
    "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
    Long::class.java, loginId,
))

private fun insertRosterGeneration(jdbc: JdbcTemplate, number: Int): Long = requireNotNull(jdbc.queryForObject(
    """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
       VALUES (?, ?, ?, ?) RETURNING id""".trimIndent(),
    Long::class.java, number, "${number}기", LocalDate.of(1800 + number % 100, 1, 1), LocalDate.of(1800 + number % 100, 12, 31),
))
