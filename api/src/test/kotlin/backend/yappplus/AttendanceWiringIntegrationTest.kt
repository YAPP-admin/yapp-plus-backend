package backend.yappplus

import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.StartAttendanceCommand
import backend.yappplus.attendance.application.StartAttendanceUseCase
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles
import org.testcontainers.postgresql.PostgreSQLContainer

@ActiveProfiles("db", "lambda")
@SpringBootTest
@Import(AttendanceWiringTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
class AttendanceWiringIntegrationTest @Autowired constructor(
    private val startAttendanceUseCase: StartAttendanceUseCase,
    private val attendanceCommandPort: AttendanceCommandPort,
    private val environment: Environment,
) : FunSpec({
    test("lambda profile은 단일 연결 풀과 짧은 연결 제한 시간을 사용한다") {
        environment.getProperty("spring.datasource.hikari.minimum-idle", Int::class.java) shouldBe 0
        environment.getProperty("spring.datasource.hikari.maximum-pool-size", Int::class.java) shouldBe 1
        environment.getProperty("spring.datasource.hikari.connection-timeout", Long::class.java) shouldBe 10_000L
        environment.getProperty("spring.datasource.hikari.data-source-properties.prepareThreshold") shouldBe "0"
    }

    test("db profile에서 출석 application 계약과 persistence port가 연결된다") {
        startAttendanceUseCase shouldNotBe null
        attendanceCommandPort shouldNotBe null
    }

    test("inbound use case 호출이 실제 persistence adapter까지 도달한다") {
        shouldThrow<AttendanceSessionNotFoundException> {
            startAttendanceUseCase.startAttendance(
                StartAttendanceCommand(
                    sessionId = SessionId(Long.MAX_VALUE),
                    issuedByMembershipId = MembershipId(Long.MAX_VALUE),
                ),
            )
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AttendanceWiringTestContainerConfiguration {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
