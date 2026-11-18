package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceReportSubmitted
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.SubmitAttendanceReportCommand
import backend.yappplus.attendance.application.SubmitAttendanceReportUseCase
import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant

@WebMvcTest(controllers = [AttendanceReportController::class])
@Import(AttendanceReportControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AttendanceReportControllerTest @Autowired constructor(
    private val mvc: MockMvc,
    private val useCase: MutableReportUseCase,
) : FunSpec({
    beforeTest { useCase.failure = null }

    test("세 종류 모두 접수 기한 종료 또는 마감 오류를 기존 409 코드로 응답한다") {
        useCase.failure = AttendanceReportWindowClosedException()
        listOf("LATE", "EARLY_LEAVE", "ABSENT").forEach { type ->
            mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"type":"$type"}"""))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_UNAVAILABLE"))
        }
    }

    test("기한 내 보고는 세션 식별자와 서버 제출 시각을 반환한다") {
        mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
            .contentType(MediaType.APPLICATION_JSON).content("""{"type":"ABSENT","reason":"개인 사유"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.sessionId").value(42))
            .andExpect(jsonPath("$.submittedAt").value("2026-11-21T04:59:59Z"))
    }

    test("인증 없는 보고 요청은 401로 차단한다") {
        mvc.perform(post("/api/attendance-reports").contentType(MediaType.APPLICATION_JSON).content("""{"type":"LATE"}"""))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AttendanceReportControllerTestConfiguration {
    @Bean fun reportUseCase() = MutableReportUseCase()
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun authenticationPort() = AccessTokenAuthenticationPort { token, _ -> UserId(7).takeIf { token == "report-test-token" } }
    @Bean fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock) = UserAuthenticationFilter(port, clock)
}

internal class MutableReportUseCase : SubmitAttendanceReportUseCase {
    var failure: RuntimeException? = null
    override fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted {
        failure?.let { throw it }
        return AttendanceReportSubmitted(SessionId(42), Instant.parse("2026-11-21T04:59:59Z"))
    }
}
