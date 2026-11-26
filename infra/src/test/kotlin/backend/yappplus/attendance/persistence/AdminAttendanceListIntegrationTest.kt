package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AttendancePersistenceException
import io.kotest.assertions.throwables.shouldThrow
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
import org.springframework.jdbc.core.RowMapper
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.TransactionSystemException
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [AdminAttendanceListTestApplication::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.connection-timeout=1000",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceListIntegrationTest @Autowired constructor(
    private val attendance: AdminAttendancePort,
    private val postgres: PostgreSQLContainer,
    private val jdbc: AttendanceListJdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
    private val events: PostgresAttendanceEventAdapter,
) : BehaviorSpec({
    given("연결 풀 1개로 미마감 출석을 조회하면") {
        then("회원 1명과 100명 모두 세 번의 SELECT로 반환하고 출석 행 없는 회원도 식별한다") {
            AttendanceListFixture(jdbc).use { fixture ->
                val first = fixture.player()
                jdbc.selectCount = 0
                attendance.list(GenerationId(fixture.generation), fixture.session, null, 100).items.single().let {
                    it.membershipId shouldBe first
                    it.status shouldBe AttendancePresenceStatus.UNDECIDED
                    it.scoreDelta shouldBe null
                }
                selectCount(jdbc) shouldBe 3
                repeat(99) { fixture.player() }
                jdbc.selectCount = 0
                attendance.list(GenerationId(fixture.generation), fixture.session, null, 100).let {
                    it.items.size shouldBe 100
                    it.items.map { row -> row.membershipId }.toSet().size shouldBe 100
                    it.nextCursor shouldBe null
                }
                selectCount(jdbc) shouldBe 3
            }
        }
    }
    given("서로 다른 회원에게 여러 종류와 레거시 종류의 보고가 있으면") {
        then("종류별 최신 보고로 계산하고 표시 보고의 동시각 우선순위와 회원 경계를 유지한다") {
            AttendanceListFixture(jdbc).use { f ->
                val reported = f.player()
                val unreported = f.player()
                f.record(reported, -99)
                f.record(unreported, null)
                f.report(reported, "ONE_HOUR_LATE", f.start.minusSeconds(120), "이전")
                f.report(reported, "LATE", f.start.minusSeconds(60), "최신 지각")
                f.report(reported, "EARLY_LEAVE", f.start.minusSeconds(60), "동시각 조퇴")
                val rows = attendance.list(GenerationId(f.generation), f.session, null, 20).items
                rows[0].scoreDelta shouldBe -4
                rows[0].latestReportType shouldBe "EARLY_LEAVE"
                rows[0].latestReportReason shouldBe "동시각 조퇴"
                rows[1].scoreDelta shouldBe -10
                f.closeSession()
                jdbc.selectCount = 0
                val closed = attendance.list(GenerationId(f.generation), f.session, null, 20).items
                closed[0].scoreDelta shouldBe -99
                // A closed record exposes its stored score; missing snapshots are not replaced by estimates.
                closed[1].scoreDelta shouldBe null
                selectCount(jdbc) shouldBe 3
                jdbc.update("UPDATE attendance_records SET score_delta=-7 WHERE session_id=?", f.session)
                jdbc.selectCount = 0
                attendance.list(GenerationId(f.generation), f.session, null, 20).items.map { it.scoreDelta } shouldBe listOf(-7, -7)
                selectCount(jdbc) shouldBe 2
            }
        }
    }
    given("점수에 반영되는 최신 보고의 종류와 회원이 다르면") {
        then("legacy 지각을 정규화하고 최신 보고와 조퇴·결석 보고를 각각 전달한다") {
            AttendanceListFixture(jdbc).use { f ->
                val legacy = f.player()
                val latestIneligible = f.player()
                val early = f.player()
                val absent = f.player()
                f.record(legacy, null)
                f.record(latestIneligible, null)
                f.report(legacy, "THREE_HOUR_LATE", f.start.minusSeconds(60), "레거시만 존재")
                f.report(latestIneligible, "LATE", f.start.minusSeconds(60), "이전 유효")
                f.report(latestIneligible, "LATE", f.start.plusSeconds(1900), "최신 무효")
                f.record(early, null)
                jdbc.update("UPDATE attendance_records SET presence_status='EARLY_LEAVE',checked_in_at=?,early_leave_at=? WHERE session_id=? AND membership_id=?",
                    Timestamp.from(f.start), Timestamp.from(f.start.plusSeconds(12600)), f.session, early)
                f.report(early, "EARLY_LEAVE", f.start.minusSeconds(60), "조퇴 보고")
                jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status) VALUES (?,?,?,'ABSENT')", f.generation, f.session, absent)
                f.report(absent, "ABSENT", f.start.minusSeconds(48 * 3600), "결석 보고")
                attendance.list(GenerationId(f.generation), f.session, null, 20).items.map { it.scoreDelta } shouldBe
                    listOf(-4, -10, -4, -12)
            }
        }
    }
    given("목록을 읽은 직후 다른 연결이 사전 보고를 추가하면") {
        then("현재 응답은 최초 스냅샷을 유지하고 다음 요청부터 새 데이터를 반영한다") {
            AttendanceListFixture(jdbc).use { f ->
                val member = f.player()
                f.record(member, null)
                jdbc.afterRosterRead = {
                    DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { writer ->
                        writer.prepareStatement("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','동시 보고',?)").use { statement ->
                            statement.setLong(1, f.generation)
                            statement.setLong(2, f.session)
                            statement.setLong(3, member)
                            statement.setTimestamp(4, Timestamp.from(f.start.minusSeconds(60)))
                            statement.executeUpdate()
                        }
                    }
                }
                try {
                    attendance.list(GenerationId(f.generation), f.session, null, 20).items.single().scoreDelta shouldBe -10
                } finally {
                    jdbc.afterRosterRead = null
                }
                attendance.list(GenerationId(f.generation), f.session, null, 20).items.single().scoreDelta shouldBe -4
            }
        }
    }
    given("읽기 트랜잭션의 시작 또는 커밋이 실패하면") {
        then("트랜잭션 경계 밖의 오류도 application 저장소 예외로 변환한다") {
            val beginFailure = object : PlatformTransactionManager by transactionManager {
                override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
                    throw CannotCreateTransactionException("test begin failure")
                }
            }
            shouldThrow<AttendancePersistenceException> {
                PostgresAdminAttendanceAdapter(jdbc, events, beginFailure).list(GenerationId(1), 1, null, 20)
            }
            AttendanceListFixture(jdbc).use { f ->
                val commitFailure = object : PlatformTransactionManager by transactionManager {
                    override fun commit(status: TransactionStatus) {
                        transactionManager.commit(status)
                        throw TransactionSystemException("test commit failure")
                    }
                }
                shouldThrow<AttendancePersistenceException> {
                    PostgresAdminAttendanceAdapter(jdbc, events, commitFailure)
                        .list(GenerationId(f.generation), f.session, null, 20)
                }
                attendance.list(GenerationId(f.generation), f.session, null, 20).items shouldBe emptyList()
            }
        }
    }
    given("페이지 크기의 정확한 배수인 회원 목록을 순회하면") {
        then("크기 1과 2 모두 경계 회원을 빠뜨리지 않고 마지막과 빈 페이지는 커서가 없다") {
            AttendanceListFixture(jdbc).use { f ->
                val expected = List(4) { f.player() }
                listOf(1, 2).forEach { size ->
                    var cursor: Long? = null
                    val actual = mutableListOf<Long>()
                    do {
                        val page = attendance.list(GenerationId(f.generation), f.session, cursor, size)
                        actual += page.items.map { it.membershipId }
                        cursor = page.nextCursor
                        cursor?.let { it shouldBe page.items.last().membershipId }
                    } while (cursor != null)
                    actual shouldBe expected
                }
                jdbc.selectCount = 0
                attendance.list(GenerationId(f.generation), f.session, expected.last(), 2).let {
                    it.items shouldBe emptyList()
                    it.nextCursor shouldBe null
                }
                selectCount(jdbc) shouldBe 2
            }
        }
    }
})

private fun selectCount(jdbc: AttendanceListJdbcTemplate): Int = jdbc.selectCount

internal class AttendanceListJdbcTemplate(dataSource: DataSource) : JdbcTemplate(dataSource) {
    var selectCount = 0
    var afterRosterRead: (() -> Unit)? = null

    override fun <T : Any?> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): List<T> {
        selectCount++
        val rows = super.query(sql, rowMapper, *args)
        if (sql.contains("FROM memberships m")) afterRosterRead?.invoke()
        return rows
    }
}

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAdminAttendanceAdapter::class, PostgresAttendanceEventAdapter::class)
internal class AdminAttendanceListTestApplication {
    @Bean fun jdbcTemplate(dataSource: DataSource): AttendanceListJdbcTemplate = AttendanceListJdbcTemplate(dataSource)
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private class AttendanceListFixture(private val jdbc: JdbcTemplate) : AutoCloseable {
    val start: Instant = Instant.parse("2026-11-21T04:00:00Z")
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (83168,'목록 회귀','2026-01-01','2026-12-31') RETURNING id", Long::class.java)!!
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'목록 세션','REGULAR',?,?,'장소') RETURNING id", Long::class.java, generation, Timestamp.from(start), Timestamp.from(start.plusSeconds(14400)))!!
    private val users = mutableListOf<Long>()

    fun player(): Long {
        val marker = UUID.randomUUID().toString()
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('목록 회원',?,'APPLE',?) RETURNING id", Long::class.java, "+8210${(users.size + 1).toString().padStart(8, '0')}", marker)!!
        users += user
        return jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER','PM',CURRENT_DATE,now()) RETURNING id", Long::class.java, user, generation)!!
    }
    fun record(member: Long, storedScore: Int?) {
        jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method,score_delta) VALUES (?,?,?,'LATE_ONE_HOUR',?,'CODE',?)", generation, session, member, Timestamp.from(start.plusSeconds(1800)), storedScore)
    }
    fun report(member: Long, type: String, submittedAt: Instant, reason: String) {
        jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,?,?,?)", generation, session, member, type, reason, Timestamp.from(submittedAt))
    }
    fun closeSession() { jdbc.update("UPDATE sessions SET attendance_closed_at=now() WHERE id=?", session) }
    override fun close() {
        jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
        jdbc.update("DELETE FROM attendance_records WHERE session_id=?", session)
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE generation_id=?", generation)
        users.forEach { jdbc.update("DELETE FROM users WHERE id=?", it) }
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
}
