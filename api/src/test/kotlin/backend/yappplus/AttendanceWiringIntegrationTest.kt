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
import io.kotest.matchers.shouldNotBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

@SpringBootTest(classes = [YappplusApplication::class])
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
class AttendanceWiringIntegrationTest @Autowired constructor(
    private val startAttendanceUseCase: StartAttendanceUseCase,
    private val attendanceCommandPort: AttendanceCommandPort,
) : FunSpec({
    test("출석 애플리케이션 계약과 영속성 포트가 연결된다") {
        startAttendanceUseCase shouldNotBe null
        attendanceCommandPort shouldNotBe null
    }

    test("인바운드 유스케이스 호출이 실제 영속성 어댑터까지 도달한다") {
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
