package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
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
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.LocalDate

@SpringBootTest(
    classes = [AdminAttendanceGenerationBoundaryTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
class AdminAttendanceGenerationBoundaryIntegrationTest @Autowired constructor(
    private val port: AdminAttendancePort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("다른 기수에 속한 세션의 식별자를 전달하면") {
        val actualGenerationId = insertGeneration(jdbc, 901)
        val otherGenerationId = insertGeneration(jdbc, 902)
        val sessionId = jdbc.queryForObject(
            """INSERT INTO sessions (generation_id, name, session_type, starts_at, ends_at, location_name)
                VALUES (?, '경계 검증 세션', 'REGULAR', '2026-11-07T05:00:00Z', '2026-11-07T09:00:00Z', '장소') RETURNING id""",
            Long::class.java,
            actualGenerationId,
        )!!
        val wrongGeneration = GenerationId(otherGenerationId)
        val staff = StaffId(1)

        then("조회와 네 관리 작업 모두 세션 없음으로 거절하고 출석 마감 상태를 변경하지 않는다") {
            shouldThrow<AttendanceSessionNotFoundException> { port.list(wrongGeneration, sessionId, null, 20) }
            shouldThrow<AttendanceSessionNotFoundException> {
                port.overrideStatus(wrongGeneration, sessionId, MembershipId(1), setOf(StaffAttendanceSelection.PRESENT), null, null, null, staff)
            }
            shouldThrow<AttendanceSessionNotFoundException> { port.toggleBadge(wrongGeneration, sessionId, MembershipId(1), true, staff) }
            shouldThrow<AttendanceSessionNotFoundException> { port.close(wrongGeneration, sessionId, staff) }
            shouldThrow<AttendanceSessionNotFoundException> { port.cancelClose(wrongGeneration, sessionId, staff) }
            jdbc.queryForObject("SELECT attendance_closed_at IS NULL FROM sessions WHERE id = ?", Boolean::class.java, sessionId) shouldBe true
            port.list(GenerationId(actualGenerationId), sessionId, null, 20).items shouldBe emptyList()
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAdminAttendanceAdapter::class, PostgresAttendanceEventAdapter::class)
internal class AdminAttendanceGenerationBoundaryTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertGeneration(jdbc: JdbcTemplate, number: Int): Long = jdbc.queryForObject(
    """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
        VALUES (?, ?, ?, ?) RETURNING id""",
    Long::class.java,
    number,
    "${number}기",
    LocalDate.of(2000 + number, 1, 1),
    LocalDate.of(2000 + number, 12, 31),
)!!
