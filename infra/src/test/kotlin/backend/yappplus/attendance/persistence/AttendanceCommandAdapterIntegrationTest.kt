package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.application.AttendanceAlreadyStartedException
import backend.yappplus.attendance.application.AttendanceCommandService
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceUnavailableException
import backend.yappplus.attendance.application.InvalidAttendanceCodeException
import backend.yappplus.attendance.application.ReissueAttendanceCodeCommand
import backend.yappplus.attendance.application.StartAttendanceCommand
import backend.yappplus.attendance.application.VerifyAttendanceCodeCommand
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.session.SessionId
import backend.yappplus.transaction.SpringTransactionRunner
import backend.yappplus.user.MembershipId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@SpringBootTest(
    classes = [AttendanceCommandAdapterTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
class AttendanceCommandAdapterIntegrationTest @Autowired constructor(
    private val attendanceCommandPort: AttendanceCommandPort,
    private val transactionRunner: TransactionRunner,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val clock = Clock.fixed(Instant.parse("2026-10-17T04:00:00Z"), ZoneOffset.UTC)

    given("플레이어와 다른 상태의 멤버가 있는 오프라인 세션") {
        val fixture = createFixture(jdbcTemplate, cohortNumber = 101, subjectPrefix = "snapshot")
        val playerId = insertMember(jdbcTemplate, fixture.cohortId, "snapshot-player", "PLAYER", false)
        insertMember(jdbcTemplate, fixture.cohortId, "snapshot-deferred", "DEFERRED", false)
        insertMember(jdbcTemplate, fixture.cohortId, "snapshot-ob", "OB", false, joinedAs = "OB")
        val service = serviceWithCode(attendanceCommandPort, transactionRunner, AttendanceCode(1_234), clock)

        `when`("출석을 시작한 뒤 새 PLAYER를 추가하고 코드를 재발급하면") {
            val started = service.startAttendance(
                StartAttendanceCommand(SessionId(fixture.sessionId), MembershipId(fixture.adminMembershipId)),
            )
            insertMember(jdbcTemplate, fixture.cohortId, "snapshot-late-player", "PLAYER", false)
            service.reissueAttendanceCode(
                ReissueAttendanceCodeCommand(SessionId(fixture.sessionId), MembershipId(fixture.adminMembershipId)),
            )

            then("시작 시점의 플레이어만 출석 대상으로 남는다") {
                started.targetPlayerCount shouldBe 1
                jdbcTemplate.queryForList(
                    "SELECT membership_id FROM attendance_records WHERE session_id = ? ORDER BY membership_id",
                    Long::class.java,
                    fixture.sessionId,
                ).shouldContainExactly(playerId)
            }
        }
    }

    given("장소 URL이 없는 text-only 오프라인 세션") {
        val fixture = createFixture(jdbcTemplate, cohortNumber = 105, subjectPrefix = "text-location", locationUrl = null)
        insertMember(jdbcTemplate, fixture.cohortId, "text-location-player", "PLAYER", false)
        val service = serviceWithCode(attendanceCommandPort, transactionRunner, AttendanceCode(5_678), clock)

        `when`("출석을 시작하면") {
            val started = service.startAttendance(
                StartAttendanceCommand(SessionId(fixture.sessionId), MembershipId(fixture.adminMembershipId)),
            )

            then("기존 출결 adapter가 nullable URL 세션을 정상적으로 읽는다") {
                started.targetPlayerCount shouldBe 1
            }
        }
    }

    given("시작 전에 일부 출석 행이 존재하는 세션") {
        val fixture = createFixture(jdbcTemplate, cohortNumber = 102, subjectPrefix = "rollback")
        val playerId = insertMember(jdbcTemplate, fixture.cohortId, "rollback-player", "PLAYER", false)
        jdbcTemplate.update(
            "INSERT INTO attendance_records (cohort_id, session_id, membership_id) VALUES (?, ?, ?)",
            fixture.cohortId,
            fixture.sessionId,
            playerId,
        )
        val service = serviceWithCode(attendanceCommandPort, transactionRunner, AttendanceCode(2_345), clock)

        then("부분 스냅샷을 허용하지 않고 출석 코드 상태까지 롤백한다") {
            shouldThrow<AttendancePersistenceException> {
                service.startAttendance(
                    StartAttendanceCommand(SessionId(fixture.sessionId), MembershipId(fixture.adminMembershipId)),
                )
            }
            countRows(jdbcTemplate, "session_attendance_code_states", "session_id", fixture.sessionId) shouldBe 0
            countRows(jdbcTemplate, "attendance_records", "session_id", fixture.sessionId) shouldBe 1
        }
    }

    given("출석 대상 플레이어와 발급된 코드") {
        val fixture = createFixture(jdbcTemplate, cohortNumber = 103, subjectPrefix = "verify")
        val playerId = insertMember(jdbcTemplate, fixture.cohortId, "verify-player", "PLAYER", false)
        val service = serviceWithCode(attendanceCommandPort, transactionRunner, AttendanceCode(3_456), clock)
        service.startAttendance(
            StartAttendanceCommand(SessionId(fixture.sessionId), MembershipId(fixture.adminMembershipId)),
        )

        then("틀린 코드는 상태를 바꾸지 않고 올바른 코드는 한 번만 출석 처리한다") {
            shouldThrow<InvalidAttendanceCodeException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(
                        SessionId(fixture.sessionId),
                        MembershipId(playerId),
                        AttendanceCode(9_999),
                    ),
                )
            }
            attendanceStatus(jdbcTemplate, fixture.sessionId, playerId) shouldBe "UNDECIDED"

            service.verifyAttendanceCode(
                VerifyAttendanceCodeCommand(
                    SessionId(fixture.sessionId),
                    MembershipId(playerId),
                    AttendanceCode(3_456),
                ),
            )
            attendanceStatus(jdbcTemplate, fixture.sessionId, playerId) shouldBe "PRESENT"

            shouldThrow<AttendanceUnavailableException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(
                        SessionId(fixture.sessionId),
                        MembershipId(playerId),
                        AttendanceCode(3_456),
                    ),
                )
            }
        }
    }

    given("같은 세션에 동시에 들어온 두 최초 발급 요청") {
        val fixture = createFixture(jdbcTemplate, cohortNumber = 104, subjectPrefix = "concurrent")
        insertMember(jdbcTemplate, fixture.cohortId, "concurrent-player", "PLAYER", false)
        val backendProcessIds = ConcurrentHashMap.newKeySet<Int>()
        val recordingRunner = object : TransactionRunner {
            override fun <T : Any> required(block: () -> T): T = transactionRunner.required {
                backendProcessIds += jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!
                block()
            }
        }
        val service = AttendanceCommandService(
            attendanceCommandPort,
            recordingRunner,
            FixedCodeGenerator(AttendanceCode(4_567)),
            clock,
        )
        val startBarrier = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        `when`("서로 다른 transaction과 connection에서 동시에 시작하면") {
            val futures = List(2) {
                executor.submit<Result<Any>> {
                    startBarrier.await(5, TimeUnit.SECONDS)
                    runCatching {
                        service.startAttendance(
                            StartAttendanceCommand(
                                SessionId(fixture.sessionId),
                                MembershipId(fixture.adminMembershipId),
                            ),
                        )
                    }
                }
            }
            startBarrier.countDown()
            val results = futures.map { it.get(10, TimeUnit.SECONDS) }
            executor.shutdownNow()

            then("한 요청만 성공하고 중복 상태나 출석 행을 만들지 않는다") {
                results.count { it.isSuccess } shouldBe 1
                results.single { it.isFailure }.exceptionOrNull()!!::class shouldBe AttendanceAlreadyStartedException::class
                backendProcessIds.size shouldBeExactly 2
                countRows(jdbcTemplate, "session_attendance_code_states", "session_id", fixture.sessionId) shouldBe 1
                countRows(jdbcTemplate, "attendance_records", "session_id", fixture.sessionId) shouldBe 1
            }
        }
    }

    given("스프링 트랜잭션 어댑터") {
        then("애플리케이션 비즈니스 예외는 영속성 오류로 감싸지 않는다") {
            val expected = AttendanceAlreadyStartedException()
            val actual = shouldThrow<AttendanceAlreadyStartedException> {
                transactionRunner.required<Any> { throw expected }
            }
            actual shouldBeSameInstanceAs expected
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(
    PostgresAttendanceCommandAdapter::class,
    SpringTransactionRunner::class,
)
internal class AttendanceCommandAdapterTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private class FixedCodeGenerator(private val code: AttendanceCode) : AttendanceCodeGenerator {
    override fun generate(excluding: AttendanceCode?): AttendanceCode =
        if (excluding == code) {
            AttendanceCode(if (code.value == 9_999) 1_000 else code.value + 1)
        } else {
            code
        }
}

private fun serviceWithCode(
    attendanceCommandPort: AttendanceCommandPort,
    transactionRunner: TransactionRunner,
    code: AttendanceCode,
    clock: Clock,
): AttendanceCommandService = AttendanceCommandService(
    attendanceCommandPort,
    transactionRunner,
    FixedCodeGenerator(code),
    clock,
)

private fun countRows(
    jdbcTemplate: JdbcTemplate,
    table: String,
    column: String,
    value: Long,
): Int = jdbcTemplate.queryForObject(
    "SELECT COUNT(*) FROM $table WHERE $column = ?",
    Int::class.java,
    value,
)!!

private fun attendanceStatus(
    jdbcTemplate: JdbcTemplate,
    sessionId: Long,
    membershipId: Long,
): String = jdbcTemplate.queryForObject(
    "SELECT presence_status FROM attendance_records WHERE session_id = ? AND membership_id = ?",
    String::class.java,
    sessionId,
    membershipId,
)!!

private data class AttendanceFixture(
    val cohortId: Long,
    val adminMembershipId: Long,
    val sessionId: Long,
)

private val phoneSequence = AtomicLong(10_000_000)

private fun createFixture(
    jdbcTemplate: JdbcTemplate,
    cohortNumber: Int,
    subjectPrefix: String,
    locationUrl: String? = "https://example.com/location",
): AttendanceFixture {
    val cohortId = jdbcTemplate.queryForObject(
        """
        INSERT INTO cohorts (number, name, activity_started_at, activity_ended_at)
        VALUES (?, ?, DATE '2026-10-01', DATE '2027-03-31')
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        cohortNumber,
        "${cohortNumber}기",
    )!!
    val adminMembershipId = insertMember(
        jdbcTemplate,
        cohortId,
        "$subjectPrefix-admin",
        "OB",
        true,
        joinedAs = "OB",
    )
    val sessionId = jdbcTemplate.queryForObject(
        """
        INSERT INTO sessions (
            cohort_id, name, session_type, starts_at, ends_at, location_name, location_url
        ) VALUES (
            ?, '정기 세션', 'OFFLINE',
            TIMESTAMPTZ '2026-10-17 14:00:00+09',
            TIMESTAMPTZ '2026-10-17 18:00:00+09',
            '세션장',
            ?
        )
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        cohortId,
        locationUrl,
    )!!
    return AttendanceFixture(cohortId, adminMembershipId, sessionId)
}

private fun insertMember(
    jdbcTemplate: JdbcTemplate,
    cohortId: Long,
    oidcSubject: String,
    status: String,
    isAdmin: Boolean,
    joinedAs: String = "PLAYER",
): Long {
    val userId = jdbcTemplate.queryForObject(
        """
        INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
        VALUES ('테스트 회원', ?, 'APPLE', ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        "+8210${phoneSequence.incrementAndGet()}",
        oidcSubject,
    )!!
    return jdbcTemplate.queryForObject(
        """
        INSERT INTO memberships (
            user_id, cohort_id, joined_as, status, is_admin, joined_at, status_changed_at
        ) VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        userId,
        cohortId,
        joinedAs,
        status,
        isAdmin,
    )!!
}
