package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceHistoryItem
import backend.yappplus.attendance.application.AttendanceHistorySummary
import backend.yappplus.attendance.application.AttendanceHistoryView
import backend.yappplus.attendance.application.FindAttendanceHistoryUseCase
import backend.yappplus.attendance.application.InvalidAttendanceHistoryCursorException
import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.user.UserId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@WebMvcTest(controllers = [AttendanceHistoryController::class])
@Import(AttendanceHistoryControllerTestConfig::class)
@ApplyExtension(SpringExtension::class)
internal class AttendanceHistoryControllerTest @Autowired constructor(
    private val mvc: MockMvc,
    private val useCase: StubAttendanceHistoryUseCase,
) : FunSpec({
    beforeTest { useCase.failure = null }

    test("토큰 사용자 본인의 출석 이력과 진행 요약을 반환한다") {
        mvc.perform(get("/api/attendance-history").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.summary.totalSessionCount").value(3))
            .andExpect(jsonPath("$.summary.startedSessionCount").value(2))
            .andExpect(jsonPath("$.items[0].attendanceStatus").value("PRESENT"))
            .andExpect(jsonPath("$.items[0].staffDecisionStatus").value("APPROVED"))
        useCase.lastUserId shouldBe UserId(7)
    }

    test("토큰이 없으면 401을 반환한다") {
        mvc.perform(get("/api/attendance-history"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }

    test("잘못된 cursor는 400을 반환한다") {
        useCase.failure = InvalidAttendanceHistoryCursorException()
        mvc.perform(get("/api/attendance-history?cursor=invalid").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_HISTORY_CURSOR"))
    }

    test("활성 기수가 겹치면 409를 반환한다") {
        useCase.failure = ActiveGenerationConflictException()
        mvc.perform(get("/api/attendance-history").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ACTIVE_GENERATION_CONFLICT"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AttendanceHistoryControllerTestConfig {
    @Bean fun useCase() = StubAttendanceHistoryUseCase()
    @Bean fun authPort() = AccessTokenAuthenticationPort { token, _ -> UserId(7).takeIf { token == "valid-token" } }
    @Bean fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-26T05:00:00Z"), ZoneOffset.UTC)
    @Bean fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock) = UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })
}

internal class StubAttendanceHistoryUseCase : FindAttendanceHistoryUseCase {
    var failure: RuntimeException? = null
    var lastUserId: UserId? = null
    override fun find(userId: UserId, cursor: String?): AttendanceHistoryView {
        lastUserId = userId
        failure?.let { throw it }
        return AttendanceHistoryView(
            AttendanceHistorySummary(3, 2),
            listOf(AttendanceHistoryItem(1, "팀 세션", AttendanceDisplayStatus.PRESENT, backend.yappplus.attendance.application.TeamAttendanceDecisionStatus.APPROVED)),
            null,
        )
    }
}
