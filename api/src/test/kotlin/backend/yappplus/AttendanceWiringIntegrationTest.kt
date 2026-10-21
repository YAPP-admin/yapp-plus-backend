package backend.yappplus

import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.StartAttendanceCommand
import backend.yappplus.attendance.application.StartAttendanceUseCase
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.session.SessionId
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

@ActiveProfiles("db", "lambda")
@SpringBootTest(classes = [YappplusApplication::class])
@Import(ApiTestContainerConfiguration::class)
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

    test("인바운드 유스케이스 호출이 실제 영속성 어댑터까지 도달한다") {
        shouldThrow<AttendanceSessionNotFoundException> {
            startAttendanceUseCase.startAttendance(
                StartAttendanceCommand(
                    sessionId = SessionId(Long.MAX_VALUE),
                    issuedByStaffId = StaffId(Long.MAX_VALUE),
                ),
            )
        }
    }
})
