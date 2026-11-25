package backend.yappplus.session

import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.session.application.CurrentWeekAttendanceStatus
import backend.yappplus.session.application.CurrentWeekSessionDetailView
import backend.yappplus.session.application.CurrentWeekSessionConflictException
import backend.yappplus.session.application.CurrentWeekSessionView
import backend.yappplus.session.application.CurrentGenerationNotFoundException
import backend.yappplus.session.application.FindCurrentWeekSessionUseCase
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.math.BigDecimal

@WebMvcTest(controllers = [CurrentWeekSessionController::class])
@Import(CurrentWeekSessionControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class CurrentWeekSessionControllerTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val useCase: MutableCurrentWeekSessionUseCase,
) : FunSpec({
    beforeTest {
        useCase.result = weeklySessionView(CurrentWeekAttendanceStatus.NOT_OPEN)
        useCase.failure = null
    }

    test("팀 세션 유형을 TEAM으로 응답한다") {
        val view = weeklySessionView(CurrentWeekAttendanceStatus.AVAILABLE)
        useCase.result = view.copy(session = requireNotNull(view.session).copy(type = SessionType.TEAM))
        mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.session.type").value("TEAM"))
            .andExpect(jsonPath("$.session.endTime").value("18:45:30"))
    }

    test("유효한 access token으로 이번 주 세션 전체 정보를 조회한다") {
        mockMvc.perform(
            get("/api/sessions/current-week")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.weekStartDate").value("2026-10-18"))
            .andExpect(jsonPath("$.weekEndDate").value("2026-10-24"))
            .andExpect(jsonPath("$.session.sessionId").value(42))
            .andExpect(jsonPath("$.session.type").value("REGULAR"))
            .andExpect(jsonPath("$.session.name").value("유저 플로우 리뷰"))
            .andExpect(jsonPath("$.session.date").value("2026-10-24"))
            .andExpect(jsonPath("$.session.startTime").value("14:00:00"))
            .andExpect(jsonPath("$.session.endTime").value("18:45:30"))
            .andExpect(jsonPath("$.session.location").value("DMC 첨단산업센터"))
            .andExpect(jsonPath("$.session.roadAddress").value("도로명주소"))
            .andExpect(jsonPath("$.session.latitude").value(37.1234568))
            .andExpect(jsonPath("$.session.attendanceStatus").value("NOT_OPEN"))
    }

    test("CHECKED_IN과 PENDING_APPROVAL을 포함한 다섯 상태를 이름 그대로 직렬화한다") {
        CurrentWeekAttendanceStatus.entries.forEach { state ->
            useCase.result = weeklySessionView(state)
            mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value(state.name))
        }
    }

    test("이번 주 세션이 없으면 session을 null로 반환한다") {
        useCase.result = CurrentWeekSessionView(
            LocalDate.of(2026, 10, 18),
            LocalDate.of(2026, 10, 24),
            null,
        )

        mockMvc.perform(
            get("/api/sessions/current-week")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.session").value(null as String?))
    }

    test("access token이 없거나 유효하지 않으면 401을 반환한다") {
        listOf(null, "Bearer invalid-token", "Basic valid-token", "Bearer ").forEach { authorization ->
            val request = get("/api/sessions/current-week")
            authorization?.let { request.header(HttpHeaders.AUTHORIZATION, it) }
            mockMvc.perform(request)
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        }
    }

    test("query string이 있어도 GET과 HEAD 요청은 인증한다") {
        mockMvc.perform(get("/api/sessions/current-week?source=home"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(head("/api/sessions/current-week"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(
            get("/app/api/sessions/current-week").contextPath("/app"),
        ).andExpect(status().isUnauthorized)
    }

    test("CORS preflight OPTIONS는 인증 없이 통과한다") {
        mockMvc.perform(
            options("/api/sessions/current-week")
                .header(HttpHeaders.ORIGIN, "https://web.example.test")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"),
        ).andExpect(status().isOk)
    }

    test("지원하지 않는 method와 trailing slash는 인증 우회로 2xx를 반환하지 않는다") {
        mockMvc.perform(
            post("/api/sessions/current-week")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"),
        ).andExpect(status().isUnauthorized)
        mockMvc.perform(post("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isMethodNotAllowed)
        mockMvc.perform(
            get("/api/sessions/current-week/")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        ).andExpect(status().isNotFound)
        mockMvc.perform(
            get("/api/sessions/current-week%2F")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        ).andExpect(status().is4xxClientError)
    }

    test("현재 활동 기수가 중복되면 구분 가능한 409 오류를 반환한다") {
        useCase.failure = ActiveGenerationConflictException()

        mockMvc.perform(
            get("/api/sessions/current-week")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ACTIVE_GENERATION_CONFLICT"))
    }

    test("현재 활동 기수가 없으면 404를 반환한다") {
        useCase.failure = CurrentGenerationNotFoundException()

        mockMvc.perform(
            get("/api/sessions/current-week")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("CURRENT_GENERATION_NOT_FOUND"))
    }

    test("이번 주 토요일 세션이 중복되면 구분 가능한 409 오류를 반환한다") {
        useCase.failure = CurrentWeekSessionConflictException()

        mockMvc.perform(
            get("/api/sessions/current-week")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("CURRENT_WEEK_SESSION_CONFLICT"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class CurrentWeekSessionControllerTestConfiguration {
    @Bean
    fun useCase(): MutableCurrentWeekSessionUseCase = MutableCurrentWeekSessionUseCase()

    @Bean
    fun accessTokenAuthenticationPort(): AccessTokenAuthenticationPort = AccessTokenAuthenticationPort { token, _ ->
        UserId(7).takeIf { token == "valid-token" }
    }

    @Bean
    fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-21T00:00:00Z"), ZoneOffset.UTC)

    @Bean
    fun userAuthenticationFilter(
        port: AccessTokenAuthenticationPort,
        clock: Clock,
    ): UserAuthenticationFilter = UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })
}

internal class MutableCurrentWeekSessionUseCase : FindCurrentWeekSessionUseCase {
    var result: CurrentWeekSessionView = weeklySessionView(CurrentWeekAttendanceStatus.NOT_OPEN)
    var failure: RuntimeException? = null

    override fun find(userId: UserId): CurrentWeekSessionView {
        failure?.let { throw it }
        return result
    }
}

private fun weeklySessionView(status: CurrentWeekAttendanceStatus): CurrentWeekSessionView = CurrentWeekSessionView(
    weekStartDate = LocalDate.of(2026, 10, 18),
    weekEndDate = LocalDate.of(2026, 10, 24),
    session = CurrentWeekSessionDetailView(
        sessionId = 42,
        type = SessionType.REGULAR,
        name = "유저 플로우 리뷰",
        date = LocalDate.of(2026, 10, 24),
        startTime = LocalTime.of(14, 0),
        endTime = LocalTime.of(18, 45, 30),
        location = "DMC 첨단산업센터",
        attendanceStatus = status,
        roadAddress = "도로명주소",
        latitude = BigDecimal("37.1234568"),
        longitude = BigDecimal("127.1234568"),
        detailAddress = "2층",
    ),
)
