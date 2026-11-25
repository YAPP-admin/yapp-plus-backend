package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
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
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@SpringBootTest(classes = [AdminAttendanceOverrideScoreTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceOverrideScoreIntegrationTest @Autowired constructor(
    private val attendance: AdminAttendancePort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("3시간을 넘겨 도착하고 조퇴 시각도 남은 PLAYER") {
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (985, '정정점수', '2026-01-01', '2026-12-31') RETURNING id",
            Long::class.java,
        )!!
        val user = jdbc.queryForObject(
            "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('정정회원', ?, 'APPLE', ?) RETURNING id",
            Long::class.java, "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString(),
        )!!
        val member = MembershipId(jdbc.queryForObject(
            "INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', now(), now()) RETURNING id",
            Long::class.java, user, generation,
        )!!)
        // PostgreSQL은 마이크로초로 저장하므로 나노초 fixture를 DB 정밀도에 맞춘다.
        val start = Instant.ofEpochSecond(Instant.now().minusSeconds(4 * 3600).epochSecond, 123_456_789)
            .truncatedTo(ChronoUnit.MICROS)
        val end = start.plusSeconds(5 * 3600)
        val checkedInAt = start.plusSeconds(3 * 3600 + 60)
        val session = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '정정 세션', 'REGULAR', ?, ?, '장소') RETURNING id",
            Long::class.java, generation, Timestamp.from(start), Timestamp.from(end),
        )!!
        jdbc.update(
            "INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, early_leave_at, verification_method) VALUES (?, ?, ?, 'PRESENT', ?, ?, 'CODE')",
            generation, session, member.value, Timestamp.from(checkedInAt), Timestamp.from(end.minusSeconds(3600)),
        )
        val staff = StaffId(jdbc.queryForObject(
            "INSERT INTO staff(login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "override-${UUID.randomUUID()}",
        )!!)

        `when`("운영진이 PRESENT로 정정하고 마감한 뒤 LATE로 다시 정정하면") {
            attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.PRESENT, "현장 확인", null, null, staff)
            then("보존된 사건 시각과 무관하게 예상 점수는 0이다") {
                attendance.list(GenerationId(generation), session, null, 20).items.single().scoreDelta shouldBe 0
            }
            attendance.close(GenerationId(generation), session, staff)
            then("마감 저장 점수도 0이다") {
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ?", Int::class.java, session) shouldBe 0
            }
            attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.LATE_THREE_HOUR, "지각 정정", null, null, staff)
            then("3시간 초과 실제 도착과 보존된 한 시간 조퇴를 모두 감점한다") {
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ?", Int::class.java, session) shouldBe -24
            }
            then("긴 조퇴 상태를 현재와 감사 이력에 저장하고 마감 뒤 선택 구간을 재계산한다") {
                attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, "한 시간 구간", null, null, staff)
                attendance.list(GenerationId(generation), session, null, 20).items.single().let {
                    it.status shouldBe AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR
                    it.checkedInAt shouldBe checkedInAt
                    it.earlyLeaveAt shouldBe end.minusSeconds(3600)
                    it.scoreDelta shouldBe -24
                }
                attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR, "세 시간 구간", null, null, staff)
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id=?", Int::class.java, session) shouldBe -28
                jdbc.queryForObject("SELECT presence_status FROM attendance_record_histories WHERE attendance_record_id=(SELECT id FROM attendance_records WHERE session_id=?) ORDER BY id DESC LIMIT 1", String::class.java, session) shouldBe "EARLY_LEAVE_ONE_HOUR"
                attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.PRESENT, "현장 확인", null, null, staff)
                jdbc.queryForObject("SELECT presence_status FROM attendance_record_histories WHERE attendance_record_id=(SELECT id FROM attendance_records WHERE session_id=?) ORDER BY id DESC LIMIT 1", String::class.java, session) shouldBe "EARLY_LEAVE_THREE_HOUR"
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id=?", Int::class.java, session) shouldBe 0
                listOf("attendance_records", "attendance_record_histories").forEach { table ->
                    jdbc.queryForObject("SELECT character_maximum_length FROM information_schema.columns WHERE table_schema='public' AND table_name=? AND column_name='presence_status'", Int::class.java, table) shouldBe 30
                }
                val historyCount = jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE generation_id=?", Long::class.java, generation)
                shouldThrow<IllegalArgumentException> {
                    attendance.overrideStatus(GenerationId(generation), session, member, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR, "역전", null, checkedInAt.minusSeconds(1), staff)
                }
                jdbc.queryForObject("SELECT count(*) FROM attendance_record_histories WHERE generation_id=?", Long::class.java, generation) shouldBe historyCount
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id=?", String::class.java, session) shouldBe "PRESENT"
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAdminAttendanceAdapter::class, PostgresAttendanceEventAdapter::class)
internal class AdminAttendanceOverrideScoreTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
