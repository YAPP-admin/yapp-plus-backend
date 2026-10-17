package backend.yappplus.session.persistence

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.DeleteSessionResult
import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionDateConflictException
import backend.yappplus.session.application.SessionTransactionRunner
import backend.yappplus.user.GenerationId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.assertions.throwables.shouldThrow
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
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
                    type = SessionType.REGULAR,
                    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
                    endsAt = Instant.parse("2026-10-17T09:00:00Z"),
                    location = SessionLocation("강남 모임 공간"),
                ),
            )
        }

        `when`("활성 세션을 조회하면") {
            val sessions = port.findActive(GenerationId(generationId))

            then("URL 없이 저장된 장소와 빈 출결 요약을 반환한다") {
                sessions.single().session.location?.url shouldBe null
                sessions.single().attendanceStarted shouldBe false
                sessions.single().totalCount shouldBe 0
            }
        }

        `when`("같은 KST 날짜의 활성 세션 존재 여부를 확인하면") {
            then("등록된 날짜만 true를 반환한다") {
                port.activeSessionExistsOn(GenerationId(generationId), LocalDate.of(2026, 10, 17)) shouldBe true
                port.activeSessionExistsOn(GenerationId(generationId), LocalDate.of(2026, 10, 18)) shouldBe false
            }
        }

        `when`("사전 확인 뒤 동시에 같은 토요일 세션을 저장하면") {
            then("DB unique violation을 세션 날짜 충돌로 변환한다") {
                shouldThrow<SessionDateConflictException> {
                    transactionRunner.required {
                        port.insert(
                            GenerationSession(
                                generationId = GenerationId(generationId),
                                name = "동시 중복 세션",
                                type = SessionType.REGULAR,
                                startsAt = Instant.parse("2026-10-17T06:00:00Z"),
                                endsAt = Instant.parse("2026-10-17T10:00:00Z"),
                                location = SessionLocation("다른 장소"),
                            ),
                        )
                    }
                }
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

    given("세션이 없는 기수에 같은 토요일 세션을 동시에 등록하는 경우") {
        val generationId = insertGeneration(jdbcTemplate, 202)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        then("한 건만 성공하고 다른 요청은 날짜 충돌로 실패한다") {
            val results = listOf(1, 2).map { number ->
                executor.submit<Result<SessionId>> {
                    runCatching {
                        transactionRunner.required {
                            ready.countDown()
                            check(start.await(5, TimeUnit.SECONDS))
                            port.insert(
                                GenerationSession(
                                    generationId = GenerationId(generationId),
                                    name = "동시 세션 $number",
                                    type = SessionType.REGULAR,
                                    startsAt = Instant.parse("2026-10-24T0${4 + number}:00:00Z"),
                                    endsAt = Instant.parse("2026-10-24T0${7 + number}:00:00Z"),
                                    location = SessionLocation("장소 $number"),
                                ),
                            )
                        }
                    }
                }
            }
            check(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val completed = results.map { it.get(10, TimeUnit.SECONDS) }
            completed.count(Result<SessionId>::isSuccess) shouldBe 1
            completed.count { it.exceptionOrNull() is SessionDateConflictException } shouldBe 1
            executor.shutdownNow()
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
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
    LocalDate.of(1800 + number, 1, 1),
    LocalDate.of(1800 + number, 12, 31),
)!!
