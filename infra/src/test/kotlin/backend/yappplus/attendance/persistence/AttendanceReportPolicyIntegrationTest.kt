package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.AttendanceReportSelection
import backend.yappplus.attendance.application.AttendanceReportAlreadyExistsException
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.user.UserId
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
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest(classes = [AttendanceReportPolicyTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AttendanceReportPolicyIntegrationTest @Autowired constructor(
    private val reports: AttendanceReportCommandPort,
    private val jdbc: JdbcTemplate,
    private val time: MutableAttendanceReportTimeSource,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    val start = Instant.parse("2026-11-21T05:00:00Z")
    val end = start.plusSeconds(14400)
    fun submit(userId: UserId, type: AttendanceReportType, reason: String?) =
        reports.submit(userId, AttendanceReportSelection.of(listOf(type), reason ?: "테스트 사유"))

    val types = listOf(AttendanceReportType.LATE, AttendanceReportType.EARLY_LEAVE, AttendanceReportType.ABSENT)
    val tx = TransactionTemplate(transactionManager)

    fun seed(): ReportFixture {
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (978, '보고테스트', '2026-11-01', '2026-12-31') RETURNING id",
            Long::class.java)!!
        val session = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '보고 세션', 'REGULAR', ?, ?, '장소') RETURNING id",
            Long::class.java, generation, Timestamp.from(start), Timestamp.from(end))!!
        val user = jdbc.queryForObject(
            "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('보고자', '+821055551234', 'APPLE', ?) RETURNING id",
            Long::class.java, UUID.randomUUID().toString())!!
        val membership = jdbc.queryForObject(
            "INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', now(), now()) RETURNING id",
            Long::class.java, user, generation)!!
        return ReportFixture(generation, session, user, membership)
    }

    fun isolated(action: (ReportFixture) -> Unit) {
        tx.executeWithoutResult { status ->
            try { action(seed()) } finally { status.setRollbackOnly() }
        }
    }

    fun count(f: ReportFixture): Long = jdbc.queryForObject(
        "SELECT COUNT(*) FROM attendance_report_submissions WHERE membership_id = ?", Long::class.java, f.membership)!!

    given("세 종류의 보고와 토요일 세션") {
        then("금요일 예정 세션이 홈 대상이면 토요일 대신 금요일 보고를 저장한다") {
            isolated { f ->
                val friday = jdbc.queryForObject(
                    "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '금요일 세션', 'REGULAR', ?, ?, '장소') RETURNING id",
                    Long::class.java, f.generation, Timestamp.from(start.minusSeconds(86400)), Timestamp.from(end.minusSeconds(86400)),
                )!!
                time.at.set(start.minusSeconds(86400 + 3600))
                submit(UserId(f.user), AttendanceReportType.LATE, "금요일 보고").sessionId.value shouldBe friday
                jdbc.queryForObject("SELECT session_id FROM attendance_report_submissions WHERE membership_id=?", Long::class.java, f.membership) shouldBe friday
            }
        }

        then("금요일 같은 날 세션이 여러 개여도 첫 예정 세션을 선택한다") {
            isolated { f ->
                val earlier = jdbc.queryForObject(
                    "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'먼저 예정','REGULAR',?,?, '장소') RETURNING id",
                    Long::class.java, f.generation, Timestamp.from(start.minusSeconds(86400 + 7200)), Timestamp.from(end.minusSeconds(86400 + 7200)),
                )!!
                jdbc.update("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'나중 예정','REGULAR',?,?, '장소')",
                    f.generation, Timestamp.from(start.minusSeconds(86400 + 3600)), Timestamp.from(end.minusSeconds(86400 + 3600)))
                time.at.set(start.minusSeconds(86400 + 10800))
                submit(UserId(f.user), AttendanceReportType.LATE, "먼저 예정").sessionId.value shouldBe earlier
            }
        }

        then("현재 기수가 없거나 여러 개면 PLAYER 선검사보다 404·409를 먼저 반환한다") {
            isolated { f ->
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", f.membership)
                time.at.set(Instant.parse("2027-01-01T04:00:00Z"))
                shouldThrow<AttendanceReportSessionNotFoundException> {
                    submit(UserId(f.user), AttendanceReportType.LATE, "현재 기수 없음")
                }
                time.at.set(start.minusSeconds(3600))
                jdbc.execute("ALTER TABLE generations DROP CONSTRAINT ex_generations_activity_period_overlap")
                jdbc.update("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (979,'중복 기수','2026-11-01','2026-12-31')")
                shouldThrow<AttendanceReportSessionConflictException> {
                    submit(UserId(f.user), AttendanceReportType.LATE, "현재 기수 중복")
                }
                count(f) shouldBe 0L
            }
        }

        then("선택된 현재 기수의 PLAYER가 아니면 403에 해당하는 자격 오류를 반환한다") {
            isolated { f ->
                time.at.set(start.minusSeconds(3600))
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", f.membership)
                shouldThrow<AttendanceReportNotEligibleException> {
                    submit(UserId(f.user), AttendanceReportType.LATE, "자격 없음")
                }
                count(f) shouldBe 0L
            }
        }

        then("시작 직전에는 지각과 조퇴를 같은 시각으로 등록하고 두 번째 등록은 거절한다") {
            isolated { f ->
                time.at.set(start.minusNanos(2000))
                val selection = AttendanceReportSelection.of(listOf(AttendanceReportType.LATE, AttendanceReportType.EARLY_LEAVE), "공통 사유")
                val receipt = reports.submit(UserId(f.user), selection)
                receipt.sessionId.value shouldBe f.session
                receipt.submittedAt shouldBe time.at.get()
                val active = jdbc.query(
                    """SELECT report_type, reason, submitted_at, bundle_id
                       FROM active_attendance_report_submissions WHERE session_id=? AND membership_id=? ORDER BY id""",
                    { rs, _ -> listOf(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getLong(4)) },
                    f.session, f.membership,
                )
                active shouldBe listOf(
                    listOf("LATE", "공통 사유", receipt.submittedAt, receipt.reportId),
                    listOf("EARLY_LEAVE", "공통 사유", receipt.submittedAt, receipt.reportId),
                )
                time.at.set(start.minusNanos(1000))
                shouldThrow<AttendanceReportAlreadyExistsException> {
                    submit(UserId(f.user), AttendanceReportType.ABSENT, "두 번째 보고")
                }
                count(f) shouldBe 2L
            }
        }

        listOf("시작 정각" to start, "시작 직후" to start.plusNanos(1000), "진행 중" to start.plusSeconds(3600), "종료 정각" to end)
            .forEach { (label, at) ->
                then("$label 에는 다음 주 세션이 있어도 당일 보고를 거절하고 저장하지 않는다") {
                    isolated { f ->
                        jdbc.update("INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at) VALUES (?, '다음 주', 'TEAM', ?, ?)",
                            f.generation, Timestamp.from(start.plusSeconds(604800)), Timestamp.from(end.plusSeconds(604800)))
                        time.at.set(at)
                        types.forEach { type -> shouldThrow<AttendanceReportWindowClosedException> { submit(UserId(f.user), type, null) } }
                        count(f) shouldBe 0L
                    }
                }
            }

        then("시작 전 조기 마감이면 세 종류 모두 거절한다") {
            isolated { f ->
                time.at.set(start.minusSeconds(60))
                jdbc.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?", Timestamp.from(start.minusSeconds(120)), f.session)
                types.forEach { type -> shouldThrow<AttendanceReportWindowClosedException> { submit(UserId(f.user), type, null) } }
                count(f) shouldBe 0L
            }
        }

        then("종료 후에도 당일에는 보고를 거절하고 다음 날에야 미래 세션으로 연결한다") {
            isolated { f ->
                val next = jdbc.queryForObject(
                    "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at) VALUES (?, '다음 주', 'TEAM', ?, ?) RETURNING id",
                    Long::class.java, f.generation, Timestamp.from(start.plusSeconds(604800)), Timestamp.from(end.plusSeconds(604800)))!!
                time.at.set(end.plusNanos(1000))
                shouldThrow<AttendanceReportWindowClosedException> {
                    submit(UserId(f.user), AttendanceReportType.LATE, null)
                }
                time.at.set(Instant.parse("2026-11-21T15:00:00Z"))
                submit(UserId(f.user), AttendanceReportType.LATE, null).sessionId.value shouldBe next
            }
        }

        then("출석 인증 뒤에도 시작 전이면 조퇴 보고만 허용한다") {
            isolated { f ->
                time.at.set(start.minusSeconds(60))
                jdbc.update("INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method) VALUES (?, ?, ?, 'PRESENT', ?, 'CODE')",
                    f.generation, f.session, f.membership, Timestamp.from(start.minusSeconds(120)))
                submit(UserId(f.user), AttendanceReportType.EARLY_LEAVE, "조퇴 예정").sessionId.value shouldBe f.session
                listOf(AttendanceReportType.LATE, AttendanceReportType.ABSENT).forEach { type ->
                    shouldThrow<AttendanceReportBlockedByCodeAuthenticationException> { submit(UserId(f.user), type, null) }
                }
                time.at.set(start)
                shouldThrow<AttendanceReportWindowClosedException> { submit(UserId(f.user), AttendanceReportType.EARLY_LEAVE, null) }
            }
        }

        then("마감을 취소해도 세션이 시작했으면 보고를 허용하지 않는다") {
            isolated { f ->
                jdbc.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?", Timestamp.from(start.minusSeconds(120)), f.session)
                jdbc.update("UPDATE sessions SET attendance_closed_at = NULL WHERE id = ?", f.session)
                time.at.set(start)
                shouldThrow<AttendanceReportWindowClosedException> { submit(UserId(f.user), AttendanceReportType.ABSENT, null) }
                count(f) shouldBe 0L
            }
        }

        then("운영 DB 시각 구현은 실제 clock_timestamp 범위의 시각을 반환한다") {
            val before = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)!!.toInstant()
            val actual = PostgresAttendanceReportTimeSource(jdbc).now()
            val after = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)!!.toInstant()
            check(actual >= before && actual <= after)
        }
    }

    given("다른 트랜잭션이 보고에 필요한 행 잠금을 먼저 보유하면") {
        listOf("세션 시작 경과", "세션 마감", "세션 시간 변경", "소속 잠금 중 시작 경과", "출결 잠금 중 시작 경과").forEach { scenario ->
            then("$scenario 시 대기 종료 후 다시 판단해 보고를 저장하지 않는다") {
                val fixture = tx.execute { seed() }!!
                val executor = Executors.newSingleThreadExecutor()
                try {
                    if (scenario.startsWith("출결")) tx.executeWithoutResult {
                        jdbc.update("INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method) VALUES (?, ?, ?, 'PRESENT', ?, 'CODE')",
                            fixture.generation, fixture.session, fixture.membership, Timestamp.from(start.minusSeconds(120)))
                    }
                    time.at.set(start.minusSeconds(60))
                    val pid = CompletableFuture<Int>()
                    lateinit var pending: java.util.concurrent.Future<Throwable?>
                    tx.executeWithoutResult {
                        when {
                            scenario.startsWith("소속") -> jdbc.queryForObject("SELECT id FROM memberships WHERE id = ? FOR UPDATE", Long::class.java, fixture.membership)
                            scenario.startsWith("출결") -> jdbc.queryForObject("SELECT id FROM attendance_records WHERE session_id = ? AND membership_id = ? FOR UPDATE", Long::class.java, fixture.session, fixture.membership)
                            else -> jdbc.queryForObject("SELECT id FROM sessions WHERE id = ? FOR UPDATE", Long::class.java, fixture.session)
                        }
                        pending = executor.submit<Throwable?> {
                            runCatching {
                                tx.executeWithoutResult {
                                    pid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!)
                                    submit(UserId(fixture.user), AttendanceReportType.EARLY_LEAVE, null)
                                }
                            }.exceptionOrNull()
                        }
                        val waiter = pid.get(5, TimeUnit.SECONDS)
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        while (jdbc.queryForObject("SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean::class.java, waiter) != true) {
                            check(System.nanoTime() < deadline) { "보고 트랜잭션이 행 잠금을 기다리지 않았습니다." }
                            Thread.sleep(10)
                        }
                        if (scenario == "세션 시간 변경") {
                            jdbc.update("UPDATE sessions SET starts_at=?, ends_at=? WHERE id=?",
                                Timestamp.from(start.plusSeconds(120)), Timestamp.from(end.plusSeconds(120)), fixture.session)
                        } else if (scenario == "세션 마감") {
                            jdbc.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?", Timestamp.from(time.at.get()), fixture.session)
                        } else time.at.set(start)
                    }
                    val failure = pending.get(10, TimeUnit.SECONDS)
                    if (scenario == "세션 시간 변경") check(failure is AttendanceReportSessionChangedException)
                    else check(failure is AttendanceReportWindowClosedException)
                    count(fixture) shouldBe 0L
                } finally {
                    executor.shutdownNow()
                    check(executor.awaitTermination(10, TimeUnit.SECONDS))
                    tx.executeWithoutResult {
                        jdbc.update("DELETE FROM attendance_event_log WHERE membership_id = ?", fixture.membership)
                        jdbc.update("DELETE FROM attendance_report_submissions WHERE membership_id = ?", fixture.membership)
                        jdbc.update("DELETE FROM attendance_records WHERE membership_id = ?", fixture.membership)
                        jdbc.update("DELETE FROM memberships WHERE id = ?", fixture.membership)
                        jdbc.update("DELETE FROM users WHERE id = ?", fixture.user)
                        jdbc.update("DELETE FROM sessions WHERE generation_id = ?", fixture.generation)
                        jdbc.update("DELETE FROM generations WHERE id = ?", fixture.generation)
                    }
                }
            }
        }
    }

    given("보고 원본 저장 뒤 사건 로그 삽입이 실패하면") {
        then("포트를 직접 호출해도 기존 서비스 외부에서 보고 원본과 사건이 함께 롤백된다") {
            val fixture = tx.execute { seed() }!!
            try {
                time.at.set(start.minusSeconds(30))
                jdbc.execute("CREATE FUNCTION reject_attendance_event_test() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN RAISE EXCEPTION 'forced attendance event failure'; END \$\$")
                jdbc.execute("CREATE TRIGGER reject_attendance_event_test BEFORE INSERT ON attendance_event_log FOR EACH ROW EXECUTE FUNCTION reject_attendance_event_test()")
                shouldThrow<AttendancePersistenceException> {
                    submit(UserId(fixture.user), AttendanceReportType.LATE, "사전 보고")
                }
                count(fixture) shouldBe 0L
                jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE membership_id=?", Long::class.java, fixture.membership) shouldBe 0L
            } finally {
                jdbc.execute("DROP TRIGGER IF EXISTS reject_attendance_event_test ON attendance_event_log")
                jdbc.execute("DROP FUNCTION IF EXISTS reject_attendance_event_test()")
                jdbc.update("DELETE FROM attendance_event_log WHERE membership_id=?", fixture.membership)
                jdbc.update("DELETE FROM attendance_report_submissions WHERE membership_id=?", fixture.membership)
                jdbc.update("DELETE FROM memberships WHERE id=?", fixture.membership)
                jdbc.update("DELETE FROM users WHERE id=?", fixture.user)
                jdbc.update("DELETE FROM sessions WHERE id=?", fixture.session)
                jdbc.update("DELETE FROM generations WHERE id=?", fixture.generation)
            }
        }
    }
})

private data class ReportFixture(val generation: Long, val session: Long, val user: Long, val membership: Long)

internal class MutableAttendanceReportTimeSource : AttendanceReportTimeSource {
    val at = AtomicReference(Instant.parse("2026-11-20T04:00:00Z"))
    override fun now(): Instant = at.get()
}

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceReportCommandAdapter::class, PostgresAttendanceReportBundleWriter::class, PostgresAttendanceEventAdapter::class,
    backend.yappplus.session.persistence.JdbcCurrentWeekSessionQueryAdapter::class)
internal class AttendanceReportPolicyTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    @Bean fun timeSource() = MutableAttendanceReportTimeSource()
}
