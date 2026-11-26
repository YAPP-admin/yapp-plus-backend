package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.application.ClosedAttendanceCorrectionException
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
        val start = Instant.ofEpochSecond(Instant.now().minusSeconds(2 * 3600).epochSecond, 123_456_789)
            .truncatedTo(ChronoUnit.MICROS)
        val end = start.plusSeconds(4 * 3600)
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

        then("마지막 선택만 반영하고 마감 뒤 정정을 거절한다") {
            val generationId = GenerationId(generation)
            attendance.overrideStatus(generationId, session, member, setOf(StaffAttendanceSelection.LATE_THREE_HOUR, StaffAttendanceSelection.UNEXCUSED_EARLY_LEAVE_THREE_HOUR), null, staff)
            attendance.list(generationId, session, null, 20).items.single().let {
                it.effectiveStatus shouldBe AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
                it.scoreDelta shouldBe -22
                it.checkedInAt shouldBe checkedInAt
                it.earlyLeaveAt shouldBe end.minusSeconds(3600)
            }
            attendance.overrideStatus(generationId, session, member, setOf(StaffAttendanceSelection.LATE_THREE_HOUR), null, staff)
            attendance.close(generationId, session, staff)
            shouldThrow<ClosedAttendanceCorrectionException> {
                attendance.overrideStatus(generationId, session, member, setOf(StaffAttendanceSelection.PRESENT), null, staff)
            }
            attendance.list(generationId, session, null, 20).items.single().let {
                it.scoreDelta shouldBe -8
                it.selectedStatuses shouldBe setOf(StaffAttendanceSelection.LATE_THREE_HOUR)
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
