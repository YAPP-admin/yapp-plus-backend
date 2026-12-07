package backend.yappplus.session

import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.session.application.CurrentGenerationNotFoundException
import backend.yappplus.session.application.CurrentGenerationSessionItemView
import backend.yappplus.session.application.CurrentGenerationSessionsView
import backend.yappplus.session.application.FindCurrentGenerationSessionsUseCase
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.math.BigDecimal

@WebMvcTest(controllers = [CurrentGenerationSessionsController::class])
@Import(CurrentGenerationSessionsControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class CurrentGenerationSessionsControllerTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val useCase: MutableCurrentGenerationSessionsUseCase,
) : FunSpec({
    beforeTest {
        useCase.failure = null
        useCase.sessions = listOf(
            item(1, SessionType.REGULAR, "DMC"),
            item(2, SessionType.TEAM, null),
        )
    }

    test("인증 사용자가 현재 기수 전체 일정을 조회한다") {
        mockMvc.perform(
            get("/api/generations/current/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.generationNumber").value(29))
            .andExpect(jsonPath("$.sessions[0].endDate").value("2026-10-25"))
            .andExpect(jsonPath("$.sessions[1].endDate").value("2026-10-24"))
            .andExpect(jsonPath("$.sessions[0].dayOfWeek").value("SATURDAY"))
            .andExpect(jsonPath("$.sessions[0].type").value("REGULAR"))
            .andExpect(jsonPath("$.sessions[0].roadAddress").value("도로명주소"))
            .andExpect(jsonPath("$.sessions[0].latitude").value(37.1234568))
            .andExpect(jsonPath("$.sessions[1].type").value("TEAM"))
            .andExpect(jsonPath("$.sessions[1].location").value(null as String?))
            .andExpect(jsonPath("$.sessions[1].roadAddress").value(null as String?))
    }

    test("전체 일정 경로도 인증 토큰이 없으면 401을 반환한다") {
        mockMvc.perform(get("/api/generations/current/sessions"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }

    test("query·HEAD·context path에서도 전체 일정 인증을 적용한다") {
        mockMvc.perform(get("/api/generations/current/sessions?source=calendar"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(head("/api/generations/current/sessions"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(
            get("/app/api/generations/current/sessions").contextPath("/app"),
        ).andExpect(status().isUnauthorized)
    }

    test("OPTIONS만 인증에서 제외하고 지원하지 않는 변형은 2xx가 아니다") {
        mockMvc.perform(
            options("/api/generations/current/sessions")
                .header(HttpHeaders.ORIGIN, "https://web.example.test")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"),
        ).andExpect(status().isOk)
        mockMvc.perform(
            post("/api/generations/current/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"),
        ).andExpect(status().isUnauthorized)
        mockMvc.perform(post("/api/generations/current/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isMethodNotAllowed)
        mockMvc.perform(
            get("/api/generations/current/sessions/")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        ).andExpect(status().isNotFound)
        mockMvc.perform(
            get("/api/generations/current/sessions%2F")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        ).andExpect(status().is4xxClientError)
    }

    test("현재 기수가 없으면 404를 반환한다") {
        useCase.failure = CurrentGenerationNotFoundException()
        mockMvc.perform(
            get("/api/generations/current/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("CURRENT_GENERATION_NOT_FOUND"))
    }

    test("현재 기수에 세션이 없으면 빈 배열과 200을 반환한다") {
        useCase.sessions = emptyList()
        mockMvc.perform(
            get("/api/generations/current/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.sessions").isEmpty)
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class CurrentGenerationSessionsControllerTestConfiguration {
    @Bean
    fun useCase() = MutableCurrentGenerationSessionsUseCase()

    @Bean
    fun accessTokenAuthenticationPort() = AccessTokenAuthenticationPort { token, _ ->
        UserId(7).takeIf { token == "valid-token" }
    }

    @Bean
    fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC)

    @Bean
    fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock) =
        UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })
}

internal class MutableCurrentGenerationSessionsUseCase : FindCurrentGenerationSessionsUseCase {
    var failure: RuntimeException? = null
    var sessions: List<CurrentGenerationSessionItemView> = emptyList()
    override fun find(): CurrentGenerationSessionsView {
        failure?.let { throw it }
        return CurrentGenerationSessionsView(
            generationId = 29,
            generationNumber = 29,
            sessions = sessions,
        )
    }
}

private fun item(id: Long, type: SessionType, location: String?) = CurrentGenerationSessionItemView(
    sessionId = id,
    name = if (type == SessionType.REGULAR) "정규 세션" else "팀 세션",
    date = LocalDate.of(2026, 10, 24),
    endDate = LocalDate.of(2026, 10, if (type == SessionType.REGULAR) 25 else 24),
    dayOfWeek = DayOfWeek.SATURDAY,
    location = location,
    startTime = LocalTime.of(14, 0),
    endTime = LocalTime.of(18, 0),
    type = type,
    roadAddress = if (type == SessionType.REGULAR) "도로명주소" else null,
    latitude = if (type == SessionType.REGULAR) BigDecimal("37.1234568") else null,
    longitude = if (type == SessionType.REGULAR) BigDecimal("127.1234568") else null,
    detailAddress = if (type == SessionType.REGULAR) "2층" else null,
)
