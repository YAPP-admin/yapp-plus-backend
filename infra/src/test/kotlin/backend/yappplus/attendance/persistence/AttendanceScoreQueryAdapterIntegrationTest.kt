package backend.yappplus.attendance.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.application.ClosedAttendanceCorrectionException
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.attendance.application.AttendanceScoreQueryService
import backend.yappplus.attendance.application.MyAttendanceScore
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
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
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.sql.DataSource

@SpringBootTest(
    classes = [AttendanceScoreQueryTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
internal class AttendanceScoreQueryAdapterIntegrationTest @Autowired constructor(
    private val jdbc: BarrierJdbcTemplate,
    private val query: PostgresAttendanceScoreQueryAdapter,
    private val admin: PostgresAdminAttendanceAdapter,
) : BehaviorSpec({
    val clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC)
    val service = AttendanceScoreQueryService(query, clock)

    given("현재 기수의 마감 출결") {
        val fixture = scoreFixture(jdbc)
        admin.close(GenerationId(fixture.generationId), fixture.sessionId, StaffId(fixture.staffId))

        `when`("운영진이 지각과 조퇴 시각을 함께 정정하면") {
            jdbc.update("""UPDATE attendance_records SET presence_status='LATE_ONE_HOUR',
                staff_override_status='LATE_ONE_HOUR',staff_override_policy_version=2,
                checked_in_at='2026-10-17T05:01:00Z',early_leave_at='2026-10-17T05:59:59Z',score_delta=-10
                WHERE session_id=? AND membership_id=?""", fixture.sessionId, fixture.membershipId)
            then("새 수동 상태의 지각만 집계하고 보존된 조퇴 시각은 추가 감점하지 않는다") {
                val result = service.getMine(UserId(fixture.userId))
                result.totalScore shouldBe 90
                result.attendanceCount shouldBe 1
                result.lateCount shouldBe 1
                result.earlyLeaveCount shouldBe 0
                result.absentCount shouldBe 0
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?",
                    Int::class.java, fixture.sessionId, fixture.membershipId) shouldBe -10
            }
        }

        `when`("운영진이 보존된 두 시각을 둔 채 출석으로 다시 정정하면") {
            then("감점을 제거하고 출석 한 회만 센다") {
                jdbc.update("""UPDATE attendance_records SET presence_status='PRESENT',staff_override_status='PRESENT',
                    staff_override_policy_version=2,score_delta=0 WHERE session_id=? AND membership_id=?""",
                    fixture.sessionId, fixture.membershipId)
                val result = service.getMine(UserId(fixture.userId))
                result.totalScore shouldBe 100
                result.attendanceCount shouldBe 1
                result.lateCount shouldBe 0
                result.earlyLeaveCount shouldBe 0
            }
        }

        `when`("저장된 마감 점수가 확정 규칙과 다르면") {
            then("자동 보정하지 않고 무결성 오류를 반환한다") {
                jdbc.update("UPDATE attendance_records SET score_delta = -20 WHERE session_id = ? AND membership_id = ?",
                    fixture.sessionId, fixture.membershipId)
                shouldThrow<AttendanceScoreInconsistentException> { service.getMine(UserId(fixture.userId)) }
            }
        }

        `when`("마감 기록의 점수가 NULL이면") {
            then("영 점으로 간주하지 않는다") {
                jdbc.update("UPDATE attendance_records SET score_delta = NULL WHERE session_id = ? AND membership_id = ?",
                    fixture.sessionId, fixture.membershipId)
                shouldThrow<AttendanceScoreInconsistentException> { service.getMine(UserId(fixture.userId)) }
            }
        }

        `when`("당시 PLAYER였던 회원의 마감 세션 기록이 누락되면") {
            then("누락을 무결성 오류로 막고 삭제된 세션은 합산에서 제외한다") {
                jdbc.update("UPDATE attendance_records SET score_delta = 0 WHERE session_id = ? AND membership_id = ?",
                    fixture.sessionId, fixture.membershipId)
                val missingSessionId = jdbc.queryForObject("""
                    INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name, location_url, attendance_closed_at)
                    VALUES (?, '기록 누락 세션', 'REGULAR', TIMESTAMPTZ '2026-10-18 14:00:00+09',
                            TIMESTAMPTZ '2026-10-18 18:00:00+09', '테스트', 'https://example.com', CURRENT_TIMESTAMP) RETURNING id
                """.trimIndent(), Long::class.java, fixture.generationId)!!
                shouldThrow<AttendanceScoreInconsistentException> { service.getMine(UserId(fixture.userId)) }
                jdbc.update("UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", missingSessionId)
                service.getMine(UserId(fixture.userId)).totalScore shouldBe 100
            }
        }

        `when`("마감 당시 비PLAYER 자격을 상태 이력으로 복원하면") {
            then("입증된 비PLAYER 세션만 제외하고 이력 단절은 오류로 막는다") {
                jdbc.update("UPDATE memberships SET status_changed_at = TIMESTAMPTZ '2026-10-20 00:00:00+09' WHERE id = ?", fixture.membershipId)
                val firstHistoryId = jdbc.queryForObject("""
                    INSERT INTO membership_status_histories(membership_id, previous_status, changed_status, changed_at)
                    VALUES (?, 'PLAYER', 'DEFERRED', TIMESTAMPTZ '2026-10-10 00:00:00+09') RETURNING id
                """.trimIndent(), Long::class.java, fixture.membershipId)!!
                val secondHistoryId = jdbc.queryForObject("""
                    INSERT INTO membership_status_histories(membership_id, previous_status, changed_status, changed_at)
                    VALUES (?, 'DEFERRED', 'PLAYER', TIMESTAMPTZ '2026-10-20 00:00:00+09') RETURNING id
                """.trimIndent(), Long::class.java, fixture.membershipId)!!
                val historicalSessionId = jdbc.queryForObject("""
                    INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name, location_url, attendance_closed_at)
                    VALUES (?, '비PLAYER 세션', 'REGULAR', TIMESTAMPTZ '2026-10-14 14:00:00+09',
                            TIMESTAMPTZ '2026-10-14 18:00:00+09', '테스트', 'https://example.com',
                            TIMESTAMPTZ '2026-10-15 00:00:00+09') RETURNING id
                """.trimIndent(), Long::class.java, fixture.generationId)!!
                service.getMine(UserId(fixture.userId)).totalScore shouldBe 100
                jdbc.update("DELETE FROM membership_status_histories WHERE id = ?", secondHistoryId)
                shouldThrow<AttendanceScoreInconsistentException> { service.getMine(UserId(fixture.userId)) }
                jdbc.update("DELETE FROM membership_status_histories WHERE id = ?", firstHistoryId)
                jdbc.update("UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", historicalSessionId)
                jdbc.update("UPDATE memberships SET status_changed_at = joined_at WHERE id = ?", fixture.membershipId)
            }
        }
        `when`("출석 마감 뒤에 PLAYER가 가입하면") {
            then("가입 전 마감 세션은 미정 상태에서 제외하고 운영진이 확정한 뒤 집계한다") {
                val suffix = scoreSequence.incrementAndGet()
                val userId = jdbc.queryForObject("""
                    INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
                    VALUES ('후가입 회원', ?, 'APPLE', ?) RETURNING id
                """.trimIndent(), Long::class.java, "+8210999$suffix", "late-join-score-$suffix")!!
                val memberId = jdbc.queryForObject("""
                    INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at)
                    VALUES (?, ?, 'PLAYER', 'PLAYER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP) RETURNING id
                """.trimIndent(), Long::class.java, userId, fixture.generationId)!!
                admin.close(GenerationId(fixture.generationId), fixture.sessionId, StaffId(fixture.staffId))
                jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE session_id=? AND membership_id=?",
                    Int::class.java, fixture.sessionId, memberId) shouldBe 0
                jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id) VALUES (?,?,?)",
                    fixture.generationId, fixture.sessionId, memberId)
                shouldThrow<ClosedAttendanceCorrectionException> {
                    admin.overrideStatus(GenerationId(fixture.generationId), fixture.sessionId, MembershipId(memberId),
                        emptySet(), "후가입 회원 자동 판정 복원", StaffId(fixture.staffId))
                }
                val score = service.getMine(UserId(userId))
                score.totalScore shouldBe 100
                score.absentCount shouldBe 0
                score.attendanceCount shouldBe 0
                query.adminScore(memberId, fixture.generationId) shouldBe 100
                admin.overrideStatus(GenerationId(fixture.generationId), fixture.sessionId, MembershipId(memberId),
                    setOf(StaffAttendanceSelection.ABSENT), "후가입 회원 정정", StaffId(fixture.staffId))
                val correctedScore = service.getMine(UserId(userId))
                correctedScore.totalScore shouldBe 88
                correctedScore.absentCount shouldBe 1
                correctedScore.attendanceCount shouldBe 0
                query.adminScore(memberId, fixture.generationId) shouldBe 88
                jdbc.update("""DELETE FROM attendance_event_log WHERE attendance_record_id IN
                    (SELECT id FROM attendance_records WHERE session_id=? AND membership_id=?)""", fixture.sessionId, memberId)
                jdbc.update("""DELETE FROM attendance_record_histories WHERE attendance_record_id IN
                    (SELECT id FROM attendance_records WHERE session_id=? AND membership_id=?)""", fixture.sessionId, memberId)
                jdbc.update("DELETE FROM attendance_records WHERE session_id=? AND membership_id=?", fixture.sessionId, memberId)
            }
        }
        `when`("첫 조회 뒤 운영진 점수 정정이 커밋되면") {
            then("점수와 횟수를 같은 읽기 스냅샷에서 반환한다") {
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val executor = Executors.newSingleThreadExecutor()
                jdbc.barrier = entered to release
                try {
                    val future = executor.submit<MyAttendanceScore> { service.getMine(UserId(fixture.userId)) }
                    check(entered.await(10, TimeUnit.SECONDS)) { "Generation SELECT was not reached." }
                    jdbc.update("UPDATE attendance_records SET score_delta = -20 WHERE session_id = ? AND membership_id = ?",
                        fixture.sessionId, fixture.membershipId)
                    release.countDown()
                    future.get(10, TimeUnit.SECONDS).totalScore shouldBe 100
                } finally {
                    release.countDown()
                    jdbc.barrier = null
                    jdbc.update("UPDATE attendance_records SET score_delta = 0 WHERE session_id = ? AND membership_id = ?",
                        fixture.sessionId, fixture.membershipId)
                    executor.shutdownNow()
                }
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceScoreQueryAdapter::class, PostgresAdminAttendanceAdapter::class, PostgresAttendanceEventAdapter::class)
internal class AttendanceScoreQueryTestApplication {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    @Bean @Primary fun jdbc(dataSource: DataSource) = BarrierJdbcTemplate(dataSource)
}

internal class BarrierJdbcTemplate(dataSource: DataSource) : JdbcTemplate(dataSource) {
    @Volatile var barrier: Pair<CountDownLatch, CountDownLatch>? = null

    override fun <T : Any?> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): List<T> {
        val result = super.query(sql, rowMapper, *args)
        if (sql.startsWith("SELECT id FROM generations")) {
            barrier?.let { (entered, release) ->
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "Generation SELECT barrier timed out." }
            }
        }
        return result
    }
}

private data class ScoreFixture(val generationId: Long, val userId: Long, val membershipId: Long, val sessionId: Long, val staffId: Long)
private val scoreSequence = AtomicLong(1000)

private fun scoreFixture(jdbc: JdbcTemplate): ScoreFixture {
    val suffix = scoreSequence.incrementAndGet()
    val generationId = jdbc.queryForObject("""
        INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
        VALUES (?, '점수 테스트', DATE '2026-10-01', DATE '2026-11-30') RETURNING id
    """.trimIndent(), Long::class.java, (suffix + 1000).toInt())!!
    val userId = jdbc.queryForObject("""
        INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
        VALUES ('점수 회원', ?, 'APPLE', ?) RETURNING id
    """.trimIndent(), Long::class.java, "+8210999$suffix", "score-$suffix")!!
    val membershipId = jdbc.queryForObject("""
        INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at)
        VALUES (?, ?, 'PLAYER', 'PLAYER', TIMESTAMPTZ '2026-10-01 00:00:00+09', TIMESTAMPTZ '2026-10-01 00:00:00+09') RETURNING id
    """.trimIndent(), Long::class.java, userId, generationId)!!
    val staffId = jdbc.queryForObject("""
        INSERT INTO staff(login_id, password_hash)
        VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id
    """.trimIndent(), Long::class.java, "score-staff-$suffix")!!
    val sessionId = jdbc.queryForObject("""
        INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name, location_url)
        VALUES (?, '점수 세션', 'REGULAR', TIMESTAMPTZ '2026-10-17 14:00:00+09',
                TIMESTAMPTZ '2026-10-17 18:00:00+09', '테스트', 'https://example.com') RETURNING id
    """.trimIndent(), Long::class.java, generationId)!!
    return ScoreFixture(generationId, userId, membershipId, sessionId, staffId)
}
