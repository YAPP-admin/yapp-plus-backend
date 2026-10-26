package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportCommandPort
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
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

@SpringBootTest(classes = [AttendanceReportPolicyTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@Transactional
@ApplyExtension(SpringExtension::class)
internal class AttendanceReportPolicyIntegrationTest @Autowired constructor(
    private val reports: AttendanceReportCommandPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("이번 토요일 세션의 PLAYER가 있으면") {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val saturday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (978, '보고테스트', ?, ?) RETURNING id",
            Long::class.java, saturday.minusDays(1), saturday.plusDays(1))!!
        val session = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '보고 세션', 'REGULAR', ?, ?, '장소') RETURNING id",
            Long::class.java, generation, Timestamp.from(saturday.atTime(14, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant()), Timestamp.from(saturday.atTime(18, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant()))!!
        val user = jdbc.queryForObject(
            "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('보고자', ?, 'APPLE', ?) RETURNING id",
            Long::class.java, "+82105555${UUID.randomUUID().hashCode().toUInt().toString().takeLast(4).padStart(4, '0')}", UUID.randomUUID().toString())!!
        val membership = jdbc.queryForObject(
            "INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', now(), now()) RETURNING id",
            Long::class.java, user, generation)!!

        `when`("같은 종류의 지각 보고를 다시 제출하면") {
            reports.submit(UserId(user), AttendanceReportType.LATE, "첫 보고")
            val newest = reports.submit(UserId(user), AttendanceReportType.LATE, "수정 보고")
            then("두 이력을 보존하고 최신 보고를 같은 세션에 연결한다") {
                newest.sessionId.value shouldBe session
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE session_id = ? AND membership_id = ? AND report_type = 'LATE'", Long::class.java, session, membership) shouldBe 2L
            }
        }
        `when`("출석 후 조퇴를 보고하면") {
            jdbc.update("INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method) VALUES (?, ?, ?, 'PRESENT', now(), 'CODE')", generation, session, membership)
            then("조퇴 보고는 접수하고 지각 보고는 거절한다") {
                reports.submit(UserId(user), AttendanceReportType.EARLY_LEAVE, "조퇴 예정").sessionId.value shouldBe session
                shouldThrow<AttendanceReportBlockedByCodeAuthenticationException> { reports.submit(UserId(user), AttendanceReportType.LATE, null) }
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceReportCommandAdapter::class)
internal class AttendanceReportPolicyTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
