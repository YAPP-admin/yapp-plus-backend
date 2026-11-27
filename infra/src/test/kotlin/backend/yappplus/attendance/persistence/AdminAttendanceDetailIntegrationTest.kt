package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.AttendanceDetailEventType
import org.flywaydb.core.Flyway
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
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@SpringBootTest(classes = [AdminAttendanceDetailTestApp::class], properties = [
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
])
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceDetailIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val query: PostgresAdminAttendanceDetailAdapter,
    private val events: PostgresAttendanceEventAdapter,
    private val dataSource: DataSource,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    given("같은 기수의 두 소속이 한 세션에 있을 때") {
        then("복합 FK는 다른 회원의 보고를 연결하지 못하게 하고 조회는 소속별로 격리한다") {
            val fixture = DetailSqlFixture(jdbc)
            try {
                val report = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','개인 사유',?) RETURNING id",
                    Long::class.java, fixture.generation, fixture.session, fixture.first, Timestamp.from(fixture.at))!!
                shouldThrow<DataIntegrityViolationException> {
                    jdbc.update("INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,report_submission_id) VALUES (?,?,?,'REPORT_SUBMITTED',?,?)",
                        fixture.generation, fixture.session, fixture.second, Timestamp.from(fixture.at), report)
                }
                events.reportSubmitted(report)
                val first = query.find(fixture.generation, fixture.session, fixture.first, null, 21)!!
                first.summary.latestReport?.reason shouldBe "개인 사유"
                first.events.single().type shouldBe AttendanceDetailEventType.REPORT_SUBMITTED
                query.find(fixture.generation, fixture.session, fixture.second, null, 21)!!.events.size shouldBe 0
                query.find(fixture.generation + 9999, fixture.session, fixture.first, null, 21) shouldBe null
                jdbc.update("UPDATE memberships SET status='WITHDRAWN',status_changed_at=clock_timestamp(),withdrawn_at=clock_timestamp() WHERE id=?", fixture.first)
                query.find(fixture.generation, fixture.session, fixture.first, null, 21) shouldBe null
            } finally { fixture.close() }
        }
    }

    given("V47에 기존 CODE 원본이 현재 기록과 정정 전 이력에 중복되어 있을 때") {
        then("V48은 증명되는 출석을 한 사건만 만들고 없는 조퇴·배부 취소를 만들지 않는다") {
            val schema = "attendance_backfill_${UUID.randomUUID().toString().replace("-", "")}"
            jdbc.execute("CREATE SCHEMA $schema")
            fun migrate(target: String) = Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration").schemas(schema).defaultSchema(schema).target(target).load().migrate()
            migrate("47")
            dataSource.connection.use { connection ->
                val originalSchema = connection.schema
                try {
                connection.schema = schema
                val old = JdbcTemplate(SingleConnectionDataSource(connection, true))
                val staff = old.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('backfill-staff',public.crypt('test-password',public.gen_salt('bf',12))) RETURNING id", Long::class.java)!!
                val generation = old.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99156,'이관',CURRENT_DATE - 5,CURRENT_DATE + 5) RETURNING id", Long::class.java)!!
                val user = old.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('기존 회원','+821099991156','APPLE','backfill-subject') RETURNING id", Long::class.java)!!
                val member = old.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER','PM',CURRENT_DATE,CURRENT_TIMESTAMP) RETURNING id",
                    Long::class.java, user, generation)!!
                val at = Instant.parse("2026-11-21T05:01:00Z")
                val session = old.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'과거 세션','REGULAR',?,?,'장소') RETURNING id",
                    Long::class.java, generation, Timestamp.from(at.minusSeconds(60)), Timestamp.from(at.plusSeconds(3600)))!!
                val record = old.queryForObject("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method,badge_verified_by_staff_id,badge_verified_at) VALUES (?,?,?,'LATE_ONE_HOUR',?,'CODE',?,?) RETURNING id",
                    Long::class.java, generation, session, member, Timestamp.from(at), staff, Timestamp.from(at.plusSeconds(10)))!!
                old.update("INSERT INTO attendance_record_histories(attendance_record_id,generation_id,presence_status,checked_in_at,verification_method,change_reason,changed_by_staff_id,changed_at) VALUES (?,?,'LATE_ONE_HOUR',?,'CODE','현장 정정',?,?)",
                    record, generation, Timestamp.from(at), staff, Timestamp.from(at.plusSeconds(20)))
                old.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','사전 보고',?)",
                    generation, session, member, Timestamp.from(at.minusSeconds(120)))
                } finally { connection.schema = originalSchema }
            }
            migrate("48")
            dataSource.connection.use { connection ->
                val originalSchema = connection.schema
                try {
                connection.schema = schema
                val after = JdbcTemplate(SingleConnectionDataSource(connection, true))
                val counts = after.query("SELECT event_type,count(*) AS total FROM attendance_event_log GROUP BY event_type", { rs, _ -> rs.getString(1) to rs.getLong(2) }).toMap()
                counts["CODE_CHECK_IN"] shouldBe 1L
                counts["REPORT_SUBMITTED"] shouldBe 1L
                counts["BADGE_DISTRIBUTED"] shouldBe 1L
                counts["STAFF_CORRECTION"] shouldBe 1L
                counts["BADGE_CANCELLED"] shouldBe null
                after.queryForObject("SELECT next_status FROM attendance_event_log WHERE event_type='STAFF_CORRECTION'", String::class.java) shouldBe null
                after.queryForObject("SELECT legacy FROM attendance_event_log WHERE event_type='CODE_CHECK_IN'", Boolean::class.java) shouldBe true
                } finally { connection.schema = originalSchema }
            }
        }
    }

    given("상세 조회가 사용하는 PostgreSQL REPEATABLE READ 읽기 스냅샷") {
        then("동시 제출 사건이 커밋되어도 한 응답의 두 읽기 사이에는 새 행이 나타나지 않는다") {
            val fixture = DetailSqlFixture(jdbc)
            try {
                val firstReport = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','첫 보고',?) RETURNING id",
                    Long::class.java, fixture.generation, fixture.session, fixture.first, Timestamp.from(fixture.at))!!
                events.reportSubmitted(firstReport)
                val reader = TransactionTemplate(transactionManager).apply {
                    isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
                    isReadOnly = true
                }
                reader.execute {
                    val before = jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=? AND membership_id=?", Long::class.java,
                        fixture.session, fixture.first)
                    before shouldBe 1L
                    val other = CompletableFuture.supplyAsync {
                        TransactionTemplate(transactionManager).execute {
                            val next = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','후속 보고',clock_timestamp()) RETURNING id",
                                Long::class.java, fixture.generation, fixture.session, fixture.first)!!
                            events.reportSubmitted(next)
                        }
                    }
                    other.get(10, TimeUnit.SECONDS)
                    jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=? AND membership_id=?", Long::class.java,
                        fixture.session, fixture.first) shouldBe 1L
                }
                jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE session_id=? AND membership_id=?", Long::class.java,
                    fixture.session, fixture.first) shouldBe 2L
            } finally { fixture.close() }
        }
    }

    given("실제 상세 adapter의 summary 조회 직후 다른 트랜잭션이 보고를 추가하면") {
        then("첫 응답의 summary와 사건 페이지에는 둘 다 새 보고가 없고 다음 요청에서 함께 보인다") {
            val fixture = DetailSqlFixture(jdbc)
            try {
                val once = AtomicBoolean(false)
                val interceptingJdbc = object : JdbcTemplate(dataSource) {
                    override fun <T> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): List<T> {
                        val rows = super.query(sql, rowMapper, *args)
                        if (sql.contains("FROM memberships m JOIN users u") && once.compareAndSet(false, true)) {
                            val writer = CompletableFuture.supplyAsync {
                                TransactionTemplate(transactionManager).execute {
                                    val id = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','동시 보고',clock_timestamp()) RETURNING id",
                                        Long::class.java, fixture.generation, fixture.session, fixture.first)!!
                                    events.reportSubmitted(id)
                                }
                            }
                            writer.get(10, TimeUnit.SECONDS)
                        }
                        return rows
                    }
                }
                val actualAdapter = PostgresAdminAttendanceDetailAdapter(interceptingJdbc, transactionManager)
                val first = actualAdapter.find(fixture.generation, fixture.session, fixture.first, null, 21)!!
                first.summary.latestReport shouldBe null
                first.events.size shouldBe 0
                val next = query.find(fixture.generation, fixture.session, fixture.first, null, 21)!!
                next.summary.latestReport?.reason shouldBe "동시 보고"
                next.events.single().type shouldBe AttendanceDetailEventType.REPORT_SUBMITTED
            } finally { fixture.close() }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAdminAttendanceDetailAdapter::class, PostgresAttendanceEventAdapter::class)
internal class AdminAttendanceDetailTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private class DetailSqlFixture(private val jdbc: JdbcTemplate) : AutoCloseable {
    private val marker = UUID.randomUUID().toString()
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (87156,'범위 검증',CURRENT_DATE - 5,CURRENT_DATE + 5) RETURNING id", Long::class.java)!!
    private val user1 = createUser("1")
    private val user2 = createUser("2")
    val first = createMembership(user1)
    val second = createMembership(user2)
    val at: Instant = Instant.now()
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'범위 세션','REGULAR',?,?, '장소') RETURNING id",
        Long::class.java, generation, Timestamp.from(at.minusSeconds(3600)), Timestamp.from(at.plusSeconds(3600)))!!

    private fun createUser(suffix: String): Long = jdbc.queryForObject(
        "INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'APPLE',?) RETURNING id",
        Long::class.java, "회원$suffix", "+8210${marker.filter(Char::isDigit).padEnd(7,'0').take(7)}$suffix", "$marker-$suffix")!!

    private fun createMembership(userId: Long): Long = jdbc.queryForObject(
        "INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER','PM',CURRENT_DATE,CURRENT_TIMESTAMP) RETURNING id",
        Long::class.java, userId, generation)!!

    override fun close() {
        jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE id IN (?,?)", first, second)
        jdbc.update("DELETE FROM users WHERE id IN (?,?)", user1, user2)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
}
