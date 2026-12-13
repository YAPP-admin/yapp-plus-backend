package backend.yappplus.attendance.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.application.AttendanceAlreadyStartedException
import backend.yappplus.attendance.application.AttendanceCommandService
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AttendanceUnavailableException
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.InvalidAttendanceCodeException
import backend.yappplus.attendance.application.ReissueAttendanceCodeCommand
import backend.yappplus.attendance.application.StartAttendanceCommand
import backend.yappplus.attendance.application.VerifyAttendanceCodeCommand
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.AttendanceEventWritePort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.session.SessionId
import backend.yappplus.transaction.SpringTransactionRunner
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import backend.yappplus.staff.StaffId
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
import java.time.LocalDate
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
    private val attendanceEventWritePort: AttendanceEventWritePort,
    private val adminAttendance: AdminAttendancePort,
    private val transactionRunner: TransactionRunner,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val clock = Clock.fixed(Instant.parse("2026-10-17T04:00:00Z"), ZoneOffset.UTC)

    given("플레이어와 다른 상태의 멤버가 있는 정규 세션") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 101, subjectPrefix = "snapshot")
        val playerId = insertMember(jdbcTemplate, fixture.generationId, "snapshot-player", "PLAYER")
        insertMember(jdbcTemplate, fixture.generationId, "snapshot-deferred", "DEFERRED")
        insertMember(jdbcTemplate, fixture.generationId, "snapshot-ob", "OB", joinedAs = "OB")
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(1_234), clock)

        `when`("출석을 시작한 뒤 새 PLAYER를 추가하고 코드를 재발급하면") {
            val started = service.startAttendance(
                StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)),
            )
            insertMember(jdbcTemplate, fixture.generationId, "snapshot-late-player", "PLAYER")
            service.reissueAttendanceCode(
                ReissueAttendanceCodeCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)),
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

    given("장소 URL이 없는 text-only 정규 세션") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 105, subjectPrefix = "text-location", locationUrl = null)
        insertMember(jdbcTemplate, fixture.generationId, "text-location-player", "PLAYER")
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(5_678), clock)

        `when`("출석을 시작하면") {
            val started = service.startAttendance(
                StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)),
            )

            then("기존 출결 adapter가 nullable URL 세션을 정상적으로 읽는다") {
                started.targetPlayerCount shouldBe 1
            }
        }
    }

    given("새 주소와 좌표가 저장된 정규 세션") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 106, subjectPrefix = "address-location")
        jdbcTemplate.update(
            """UPDATE sessions SET location_road_address = '도로명주소', location_latitude = 37.1234568,
               location_longitude = 127.1234568, location_detail_address = '2층' WHERE id = ?""",
            fixture.sessionId,
        )
        insertMember(jdbcTemplate, fixture.generationId, "address-location-player", "PLAYER")
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(5_679), clock)

        then("출석 잠금 조회가 새 장소 필드를 포함한 세션을 복원한다") {
            service.startAttendance(StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)))
                .targetPlayerCount shouldBe 1
        }
    }

    given("코드 발급 전에 운영진이 수동 판정한 PLAYER가 있는 세션") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 102, subjectPrefix = "manual-before-code")
        val playerId = insertMember(jdbcTemplate, fixture.generationId, "manual-existing-player", "PLAYER")
        val additionalPlayerId = insertMember(jdbcTemplate, fixture.generationId, "manual-new-player", "PLAYER")
        val checkedInAt = Instant.parse("2026-10-17T04:00:30Z")
        jdbcTemplate.update(
            """INSERT INTO attendance_records (generation_id, session_id, membership_id, presence_status,
                checked_in_at, verification_method, staff_override_status)
                VALUES (?, ?, ?, 'PRESENT', ?, 'STAFF', 'PRESENT')""",
            fixture.generationId, fixture.sessionId, playerId, java.sql.Timestamp.from(checkedInAt),
        )
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(2_345), clock)

        then("기존 수동 판정을 보존하고 없는 행만 생성하며 전체 PLAYER 수를 반환한다") {
            val started = service.startAttendance(
                StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)),
            )
            started.targetPlayerCount shouldBe 2
            countRows(jdbcTemplate, "session_attendance_code_states", "session_id", fixture.sessionId) shouldBe 1
            countRows(jdbcTemplate, "attendance_records", "session_id", fixture.sessionId) shouldBe 2
            attendanceStatus(jdbcTemplate, fixture.sessionId, additionalPlayerId) shouldBe "UNDECIDED"
            val preserved = jdbcTemplate.queryForMap(
                "SELECT presence_status, checked_in_at, verification_method, staff_override_status FROM attendance_records WHERE session_id = ? AND membership_id = ?",
                fixture.sessionId, playerId,
            )
            preserved["presence_status"] shouldBe "PRESENT"
            (preserved["checked_in_at"] as java.sql.Timestamp).toInstant() shouldBe checkedInAt
            preserved["verification_method"] shouldBe "STAFF"
            preserved["staff_override_status"] shouldBe "PRESENT"
        }
    }

    given("출석 대상 플레이어와 발급된 코드") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 103, subjectPrefix = "verify")
        jdbcTemplate.update(
            "UPDATE sessions SET starts_at = clock_timestamp() - INTERVAL '30 seconds', ends_at = clock_timestamp() + INTERVAL '4 hours' WHERE id = ?",
            fixture.sessionId,
        )
        val playerId = insertMember(jdbcTemplate, fixture.generationId, "verify-player", "PLAYER")
        val playerUserId = jdbcTemplate.queryForObject("SELECT user_id FROM memberships WHERE id=?", Long::class.java, playerId)!!
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(3_456), clock)
        service.startAttendance(
            StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)),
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
                    UserId(playerUserId),
                ),
            )
            attendanceStatus(jdbcTemplate, fixture.sessionId, playerId) shouldBe "PRESENT"
            val original = jdbcTemplate.queryForMap("SELECT event_type,checked_in_at,next_status FROM attendance_event_log WHERE session_id=? AND membership_id=?",
                fixture.sessionId, playerId)
            original["event_type"] shouldBe "APP_CHECK_IN"
            original["next_status"] shouldBe "PRESENT"

            shouldThrow<AttendanceUnavailableException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(
                        SessionId(fixture.sessionId),
                        MembershipId(playerId),
                        AttendanceCode(3_456),
                        UserId(playerUserId),
                    ),
                )
            }
            adminAttendance.overrideStatus(backend.yappplus.user.GenerationId(fixture.generationId), fixture.sessionId,
                MembershipId(playerId), setOf(StaffAttendanceSelection.LATE_THREE_HOUR), "현장 정정", StaffId(fixture.staffId))
            jdbcTemplate.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=? AND membership_id=? AND event_type='APP_CHECK_IN'",
                Long::class.java, fixture.sessionId, playerId) shouldBe 1L
            val after = jdbcTemplate.queryForMap("SELECT event_type,checked_in_at,next_status FROM attendance_event_log WHERE session_id=? AND membership_id=? AND event_type='APP_CHECK_IN'",
                fixture.sessionId, playerId)
            after shouldBe original
        }
    }

    given("앱 출석 시 이력 저장이 실패하면") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 107, subjectPrefix = "event-rollback")
        jdbcTemplate.update("UPDATE sessions SET starts_at=clock_timestamp() - INTERVAL '30 seconds', ends_at=clock_timestamp() + INTERVAL '4 hours' WHERE id=?", fixture.sessionId)
        val membership = insertMember(jdbcTemplate, fixture.generationId, "event-rollback-player", "PLAYER")
        val user = jdbcTemplate.queryForObject("SELECT user_id FROM memberships WHERE id=?", Long::class.java, membership)!!
        val service = serviceWithCode(attendanceCommandPort, attendanceEventWritePort, transactionRunner, AttendanceCode(4_321), clock)
        service.startAttendance(StartAttendanceCommand(SessionId(fixture.sessionId), StaffId(fixture.staffId)))

        then("실제 출결과 사건이 함께 롤백되어 재인증할 수 있다") {
            jdbcTemplate.execute("CREATE FUNCTION reject_code_event_test() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RAISE EXCEPTION ''event rejected''; END'")
            jdbcTemplate.execute("CREATE TRIGGER reject_code_event_test BEFORE INSERT ON attendance_event_log FOR EACH ROW EXECUTE FUNCTION reject_code_event_test()")
            try {
                shouldThrow<AttendancePersistenceException> {
                    service.verifyAttendanceCode(VerifyAttendanceCodeCommand(SessionId(fixture.sessionId), MembershipId(membership),
                        AttendanceCode(4_321), UserId(user)))
                }
                attendanceStatus(jdbcTemplate, fixture.sessionId, membership) shouldBe "UNDECIDED"
                jdbcTemplate.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=? AND membership_id=?",
                    Long::class.java, fixture.sessionId, membership) shouldBe 0L
            } finally {
                jdbcTemplate.execute("DROP TRIGGER IF EXISTS reject_code_event_test ON attendance_event_log")
                jdbcTemplate.execute("DROP FUNCTION IF EXISTS reject_code_event_test()")
            }
            service.verifyAttendanceCode(VerifyAttendanceCodeCommand(SessionId(fixture.sessionId), MembershipId(membership),
                AttendanceCode(4_321), UserId(user)))
            attendanceStatus(jdbcTemplate, fixture.sessionId, membership) shouldBe "PRESENT"
        }
    }

    given("같은 세션에 동시에 들어온 두 최초 발급 요청") {
        val fixture = createFixture(jdbcTemplate, generationNumber = 104, subjectPrefix = "concurrent")
        insertMember(jdbcTemplate, fixture.generationId, "concurrent-player", "PLAYER")
        val backendProcessIds = ConcurrentHashMap.newKeySet<Int>()
        val connectionsReady = CountDownLatch(2)
        val recordingRunner = object : TransactionRunner {
            override fun <T : Any> required(block: () -> T): T = transactionRunner.required {
                backendProcessIds += jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!
                connectionsReady.countDown()
                check(connectionsReady.await(5, TimeUnit.SECONDS))
                block()
            }
        }
        val service = AttendanceCommandService(
            attendanceCommandPort,
            recordingRunner,
            FixedCodeGenerator(AttendanceCode(4_567)),
            attendanceEventWritePort,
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
                                StaffId(fixture.staffId),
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
    PostgresAttendanceEventAdapter::class,
    PostgresAdminAttendanceAdapter::class,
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
    attendanceEventWritePort: AttendanceEventWritePort,
    transactionRunner: TransactionRunner,
    code: AttendanceCode,
    clock: Clock,
): AttendanceCommandService = AttendanceCommandService(
    attendanceCommandPort,
    transactionRunner,
    FixedCodeGenerator(code),
    attendanceEventWritePort,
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
    val generationId: Long,
    val staffId: Long,
    val sessionId: Long,
)

private val phoneSequence = AtomicLong(10_000_000)

private fun createFixture(
    jdbcTemplate: JdbcTemplate,
    generationNumber: Int,
    subjectPrefix: String,
    locationUrl: String? = "https://example.com/location",
): AttendanceFixture {
    val generationId = jdbcTemplate.queryForObject(
        """
        INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
        VALUES (?, ?, ?, ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        generationNumber,
        "${generationNumber}기",
        LocalDate.of(1900 + generationNumber, 1, 1),
        LocalDate.of(1900 + generationNumber, 12, 31),
    )!!
    val staffId = insertStaff(jdbcTemplate, "$subjectPrefix-staff")
    val sessionId = jdbcTemplate.queryForObject(
        """
        INSERT INTO sessions (
            generation_id, name, session_type, starts_at, ends_at, location_name, location_url
        ) VALUES (
            ?, '정기 세션', 'REGULAR',
            TIMESTAMPTZ '2026-10-17 14:00:00+09',
            TIMESTAMPTZ '2026-10-17 18:00:00+09',
            '세션장',
            ?
        )
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        generationId,
        locationUrl,
    )!!
    return AttendanceFixture(generationId, staffId, sessionId)
}

private fun insertMember(
    jdbcTemplate: JdbcTemplate,
    generationId: Long,
    oidcSubject: String,
    status: String,
    joinedAs: String = "PLAYER",
): Long {
    val userId = insertUser(jdbcTemplate, oidcSubject)
    return jdbcTemplate.queryForObject(
        """
        INSERT INTO memberships (
            user_id, generation_id, joined_as, status, joined_at, status_changed_at
        ) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        userId,
        generationId,
        joinedAs,
        status,
    )!!
}

private fun insertUser(jdbcTemplate: JdbcTemplate, oidcSubject: String): Long =
    jdbcTemplate.queryForObject(
        """
        INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
        VALUES ('테스트 회원', ?, 'APPLE', ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        "+8210${phoneSequence.incrementAndGet()}",
        oidcSubject,
    )!!

private fun insertStaff(jdbcTemplate: JdbcTemplate, loginId: String): Long =
    jdbcTemplate.queryForObject(
        """
        INSERT INTO staff (login_id, password_hash)
        VALUES (?, '$STAFF_TEST_PASSWORD_HASH')
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        loginId,
    )!!
