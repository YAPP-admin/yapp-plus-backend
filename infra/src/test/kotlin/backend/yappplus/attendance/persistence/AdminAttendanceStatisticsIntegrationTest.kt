package backend.yappplus.attendance.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.application.AdminAttendanceStatisticsGenerationNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMembershipNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsService
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.attendance.AttendanceScoreIncidentType
import backend.yappplus.user.Position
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
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

@SpringBootTest(classes = [AdminAttendanceStatisticsTestApplication::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceStatisticsIntegrationTest @Autowired constructor(
    private val jdbc: StatisticsBarrierJdbcTemplate,
    private val port: PostgresAdminAttendanceStatisticsAdapter,
    private val scores: PostgresAttendanceScoreQueryAdapter,
) : BehaviorSpec({
    val service = AdminAttendanceStatisticsService(port)

    given("승인된 네 상태 회원과 TEAM 마감 세션") {
        then("현재 상태가 달라도 과거 PLAYER 점수를 유지하고 Position을 교집합으로 필터링한다") {
            val fixture = statisticsFixture(jdbc)
            jdbc.queryCount.set(0)
            val all = service.list(fixture.generationId, null)
            jdbc.queryCount.get() shouldBe 5
            all.map { it.name } shouldBe listOf("A PLAYER", "B OB", "C 수료", "D 유예")
            all.map { it.totalScore } shouldBe listOf(80, null, 100, 100)
            all.map { it.attendanceCount } shouldBe listOf(1, 0, 1, 1)
            all.map { it.lateCount } shouldBe listOf(1, 0, 0, 0)
            all.map { it.earlyLeaveCount } shouldBe listOf(1, 0, 0, 0)
            service.list(fixture.generationId, Position.PM).map { it.name } shouldBe listOf("A PLAYER", "B OB")
            scores.adminScores(fixture.membershipIds, fixture.generationId).getValue(fixture.membershipIds.first()) shouldBe 80
            val detail = service.detail(fixture.generationId, fixture.membershipIds.first())
            detail.deductions.map { it.status to it.delta } shouldBe listOf(
                AttendanceScoreIncidentType.LATE to -10, AttendanceScoreIncidentType.EARLY_LEAVE to -10)
            detail.deductions.map { it.sessionName } shouldBe listOf("TEAM 통계 세션", "TEAM 통계 세션")
            detail.deductions.map { it.checkedInAt } shouldBe List(2) { fixture.sessionStart.plusSeconds(60) }
        }

        then("없는 기수와 회원 없는 기수를 구분하고 다른 기수 소속은 숨긴다") {
            val fixture = statisticsFixture(jdbc)
            shouldThrow<AdminAttendanceStatisticsGenerationNotFoundException> { service.list(Long.MAX_VALUE, null) }
            val emptyGeneration = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                VALUES (?, '빈 통계 기수', DATE '2040-01-01', DATE '2040-12-31') RETURNING id""".trimIndent(),
                Long::class.java, statisticsSequence.incrementAndGet())!!
            service.list(emptyGeneration, null) shouldBe emptyList()
            shouldThrow<AdminAttendanceStatisticsMembershipNotFoundException> {
                service.detail(emptyGeneration, fixture.membershipIds.first())
            }
        }

        then("마감 당시 PLAYER 기록 누락과 저장 점수 불일치를 숨기지 않는다") {
            val fixture = statisticsFixture(jdbc)
            val missing = jdbc.queryForObject("""INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at,
                location_name, location_url, attendance_closed_at) VALUES (?, '누락 세션', 'REGULAR', ?, ?, '테스트',
                'https://example.com', ?) RETURNING id""".trimIndent(),
                Long::class.java, fixture.generationId, Timestamp.from(fixture.sessionStart.plusSeconds(3 * 86400)),
                Timestamp.from(fixture.sessionStart.plusSeconds(3 * 86400 + 14400)),
                Timestamp.from(fixture.sessionStart.plusSeconds(3 * 86400 + 18000)))!!
            shouldThrow<AttendanceScoreInconsistentException> { service.list(fixture.generationId, null) }
            jdbc.update("UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", missing)
            service.list(fixture.generationId, null).size shouldBe 4
            jdbc.update("UPDATE attendance_records SET score_delta = -14 WHERE session_id = ? AND membership_id = ?",
                fixture.sessionId, fixture.membershipIds.first())
            shouldThrow<AttendanceScoreInconsistentException> { service.detail(fixture.generationId, fixture.membershipIds.first()) }
        }

        then("회원 행을 읽은 뒤 다른 트랜잭션이 점수를 변경해도 같은 REPEATABLE_READ 스냅샷을 쓴다") {
            val fixture = statisticsFixture(jdbc)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            jdbc.barrier = entered to release
            try {
                val future = executor.submit<Int?> { service.list(fixture.generationId, null).first().totalScore }
                check(entered.await(10, TimeUnit.SECONDS))
                jdbc.update("UPDATE attendance_records SET score_delta = -14 WHERE session_id = ? AND membership_id = ?",
                    fixture.sessionId, fixture.membershipIds.first())
                release.countDown()
                future.get(10, TimeUnit.SECONDS) shouldBe 80
            } finally {
                release.countDown()
                jdbc.barrier = null
                jdbc.update("UPDATE attendance_records SET score_delta = -20 WHERE session_id = ? AND membership_id = ?",
                    fixture.sessionId, fixture.membershipIds.first())
                executor.shutdownNow()
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceScoreQueryAdapter::class, PostgresAdminAttendanceStatisticsAdapter::class)
internal class AdminAttendanceStatisticsTestApplication {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    @Bean @Primary fun jdbc(dataSource: DataSource) = StatisticsBarrierJdbcTemplate(dataSource)
}

internal class StatisticsBarrierJdbcTemplate(dataSource: DataSource) : JdbcTemplate(dataSource) {
    @Volatile var barrier: Pair<CountDownLatch, CountDownLatch>? = null
    val queryCount = AtomicInteger()
    override fun <T : Any?> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): List<T> {
        queryCount.incrementAndGet()
        val result = super.query(sql, rowMapper, *args)
        if (sql.startsWith("SELECT number FROM generations WHERE id")) {
            barrier?.let { (entered, release) ->
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        return result
    }
}

private data class StatisticsFixture(val generationId: Long, val sessionId: Long, val sessionStart: Instant,
    val membershipIds: List<Long>)
private val statisticsSequence = AtomicInteger(90000)

private fun statisticsFixture(jdbc: JdbcTemplate): StatisticsFixture {
    val suffix = statisticsSequence.incrementAndGet()
    val generationStart = LocalDate.of(2026, 10, 1).plusDays((suffix - 90001L) * 60)
    val zone = ZoneId.of("Asia/Seoul")
    val joinedAt = generationStart.atStartOfDay(zone).toInstant()
    val sessionStart = generationStart.plusDays(16).atTime(14, 0).atZone(zone).toInstant()
    val changedAt = sessionStart.plusSeconds(86400)
    val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
        VALUES (?, '통계 테스트 기수', ?, ?) RETURNING id""".trimIndent(), Long::class.java,
        suffix, generationStart, generationStart.plusDays(59))!!
    val staffId = jdbc.queryForObject("""INSERT INTO staff(login_id, password_hash)
        VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(), Long::class.java, "stats-$suffix")!!
    val members = listOf(
        Triple("A PLAYER", "PLAYER", "PM"), Triple("B OB", "OB", "PM"),
        Triple("C 수료", "COMPLETED_MEMBER", "DESIGN"), Triple("D 유예", "DEFERRED", "SERVER"),
    )
    val ids = members.mapIndexed { index, (name, status, position) ->
        val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
            VALUES (?, ?, 'APPLE', ?) RETURNING id""".trimIndent(), Long::class.java,
            name, "+8210${suffix}${index.toString().padStart(3, '0')}", "stats-$suffix-$index")!!
        val memberId = jdbc.queryForObject("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
            VALUES (?, 'APPROVED', 'STAFF', ?, ?, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java,
            userId, if (status == "OB") "OB" else "PLAYER", staffId)!!
        val joinedAs = if (status == "OB") "OB" else "PLAYER"
        val statusChangedAt = if (status == joinedAs) joinedAt else changedAt
        val membershipId = jdbc.queryForObject("""INSERT INTO memberships(user_id, member_id, generation_id,
            joined_as, status, position, joined_at, status_changed_at) VALUES (?, ?, ?, ?, ?, ?,
            ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, userId, memberId, generationId, joinedAs, status, position,
            Timestamp.from(joinedAt), Timestamp.from(statusChangedAt))!!
        if (status != joinedAs) jdbc.update("""INSERT INTO membership_status_histories(membership_id, previous_status,
            changed_status, changed_at) VALUES (?, 'PLAYER', ?, ?)""".trimIndent(),
            membershipId, status, Timestamp.from(changedAt))
        membershipId
    }
    val sessionId = jdbc.queryForObject("""INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at,
        location_name, location_url, attendance_closed_at) VALUES (?, 'TEAM 통계 세션', 'TEAM', ?, ?, NULL,
        NULL, ?) RETURNING id""".trimIndent(), Long::class.java, generationId,
        Timestamp.from(sessionStart), Timestamp.from(sessionStart.plusSeconds(14400)),
        Timestamp.from(sessionStart.plusSeconds(18000)))!!
    ids.forEachIndexed { index, membershipId ->
        if (index != 1) {
            jdbc.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status,
                checked_in_at, early_leave_at, score_delta) VALUES (?, ?, ?, 'PRESENT', ?, ?, ?)""".trimIndent(),
                generationId, sessionId, membershipId,
                Timestamp.from(if (index == 0) sessionStart.plusSeconds(60) else sessionStart),
                if (index == 0) Timestamp.from(sessionStart.plusSeconds(14340)) else null,
                if (index == 0) -20 else 0)
        }
    }
    return StatisticsFixture(generationId, sessionId, sessionStart, ids)
}
