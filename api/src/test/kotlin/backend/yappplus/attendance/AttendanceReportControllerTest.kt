package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.GetCurrentWeekAttendanceReportUseCase
import backend.yappplus.attendance.application.LatestAttendanceReport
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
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
    private val query: MutableReportQueryUseCase,
) : FunSpec({
    beforeTest {
        useCase.failure = null; useCase.commands.clear()
        query.failure = null; query.result = LatestAttendanceReport(null, null); query.userId = null
    }

    test("조회는 인증된 본인 식별자를 전달하고 nullable 키를 항상 반환한다") {
        mvc.perform(get("/api/attendance-reports/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token"))
            .andExpect(status().isOk).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().json("""{"type":null,"reason":null}"""))
        check(query.userId == UserId(7))
        query.result = LatestAttendanceReport(AttendanceReportType.EARLY_LEAVE, " 사유 ")
        mvc.perform(get("/api/attendance-reports/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token"))
            .andExpect(status().isOk).andExpect(jsonPath("$.type").value("EARLY_LEAVE"))
            .andExpect(jsonPath("$.reason").value(" 사유 "))
    }

    test("조회 port 오류는 기존 출결 보고 HTTP 오류로 변환한다") {
        listOf(
            Triple(AttendanceReportNotEligibleException(), 403, "ATTENDANCE_REPORT_NOT_ELIGIBLE"),
            Triple(AttendanceReportSessionNotFoundException(), 404, "ATTENDANCE_SESSION_NOT_FOUND"),
            Triple(AttendanceReportSessionConflictException(), 409, "ATTENDANCE_REPORT_SESSION_CONFLICT"),
            Triple(AttendancePersistenceException(IllegalStateException("internal")), 503, "ATTENDANCE_UNAVAILABLE"),
        ).forEach { (failure, expectedStatus, code) ->
            query.failure = failure
            mvc.perform(get("/api/attendance-reports/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token"))
                .andExpect(status().`is`(expectedStatus)).andExpect(jsonPath("$.code").value(code))
        }
    }


    test("세 종류 모두 접수 기한 종료 또는 마감 오류를 기존 409 코드로 응답한다") {
        useCase.failure = AttendanceReportWindowClosedException()
        listOf("LATE", "EARLY_LEAVE", "ABSENT").forEach { type ->
            mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"type":"$type","reason":"개인 사유"}"""))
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

    test("지각과 조퇴를 공통 사유로 전달하고 등록 식별자를 반환한다") {
        mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
            .contentType(MediaType.APPLICATION_JSON).content("""{"types":["LATE","EARLY_LEAVE"],"reason":"공통 사유"}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.reportId").value(128))
        check(useCase.commands.single().selection.types == setOf(AttendanceReportType.LATE, AttendanceReportType.EARLY_LEAVE))
        check(useCase.commands.single().selection.reason.value == "공통 사유")
    }

    test("인증 없는 보고 요청은 401로 차단한다") {
        mvc.perform(post("/api/attendance-reports").contentType(MediaType.APPLICATION_JSON).content("""{"type":"LATE"}"""))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }
    test("누락·null·공백·길이·타입 오류는 원문 없는 고정 400이며 유스케이스를 호출하지 않는다") {
        val invalid = listOf(
            """{"types":[],"reason":"사유"}""",
            """{"types":["LATE","LATE"],"reason":"사유"}""",
            """{"types":["LATE","ABSENT"],"reason":"사유"}""",
            """{"types":["EARLY_LEAVE","ABSENT"],"reason":"사유"}""",
            """{"types":[3],"reason":"사유"}""",
            """{"types":["LATE"],"type":"LATE","reason":"사유"}""",
            """{"type":"LATE"}""", """{"type":"LATE","reason":null}""",
            """{"type":"LATE","reason":""}""", """{"type":"LATE","reason":"가"}""",
            """{"type":"LATE","reason":"  "}""", """{"type":"LATE","reason":"${"가".repeat(31)}"}""",
            """{"type":"LATE","reason":7}""", """{"type":"LATE","reason":true}""",
            """{"type":"LATE","reason":[]}""", """{"type":"LATE","reason":{}}""",
            """{"reason":"비공개사유"}""", """{"type":null,"reason":"비공개사유"}""",
            """{"type":5,"reason":"비공개사유"}""", """{"type":"비공개유형","reason":"비공개사유"}""",
            """{"type":"LATE","reason":"비공개사유"""",
        )
        invalid.forEach { body ->
            mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REPORT"))
                .andExpect(jsonPath("$.message").value("출결 보고 요청이 올바르지 않습니다."))
        }
        check(useCase.commands.isEmpty())
    }
    test("2·30코드포인트와 이모지 경계 및 앞뒤 공백 원문을 전달한다") {
        listOf("사유", "가".repeat(30), "😀".repeat(30), " 사유 ").forEach { reason ->
            mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer report-test-token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"type":"LATE","reason":"$reason"}"""))
                .andExpect(status().isOk)
            check(useCase.commands.last().selection.reason.value == reason)
        }
    }

})

@TestConfiguration(proxyBeanMethods = false)
internal class AttendanceReportControllerTestConfiguration {
    @Bean fun queryReportUseCase() = MutableReportQueryUseCase()
    @Bean fun reportUseCase() = MutableReportUseCase()
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun authenticationPort() = AccessTokenAuthenticationPort { token, _ -> UserId(7).takeIf { token == "report-test-token" } }
    @Bean fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock) = UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })
}

internal class MutableReportUseCase : SubmitAttendanceReportUseCase {
    var failure: RuntimeException? = null
    val commands = mutableListOf<SubmitAttendanceReportCommand>()
    override fun submitAttendanceReport(command: SubmitAttendanceReportCommand): AttendanceReportSubmitted {
        commands += command
        failure?.let { throw it }
        return AttendanceReportSubmitted(SessionId(42), Instant.parse("2026-11-21T04:59:59Z"), 128)
    }
}

internal class MutableReportQueryUseCase : GetCurrentWeekAttendanceReportUseCase {
    var result = LatestAttendanceReport(null, null)
    var failure: RuntimeException? = null
    var userId: UserId? = null
    override fun getCurrentWeekAttendanceReport(userId: UserId): LatestAttendanceReport {
        this.userId = userId
        failure?.let { throw it }
        return result
    }
}
