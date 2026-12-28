package backend.yappplus.user

import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.user.application.AdminGenerationQueryFailedException
import backend.yappplus.user.application.GetAdminGenerationDetail
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import backend.yappplus.user.application.ListAdminGenerationsUseCase
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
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

@WebMvcTest(controllers = [AdminGenerationListController::class])
@Import(AdminGenerationListControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGenerationListControllerTest @Autowired constructor(private val mvc: MockMvc) : FunSpec({
    test("기수 상세는 KST 종료일을 포함하고 잘못된 ID나 미등록 기수를 구분한다") {
        fun detail(id: String) = mvc.perform(get("/api/admin/generations/{generationId}", id)
            .header(HttpHeaders.AUTHORIZATION, "Bearer staff-token"))
        detail("7").andExpect(status().isOk)
            .andExpect(jsonPath("$.generationId").value(7))
            .andExpect(jsonPath("$.generationNumber").value(29))
            .andExpect(jsonPath("$.generationName").value("29기"))
            .andExpect(jsonPath("$.activityStartDate").value("2026-11-14"))
            .andExpect(jsonPath("$.activityEndDate").value("2026-12-12"))
            .andExpect(jsonPath("$.current").value(true))
        detail("8").andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("GENERATION_NOT_FOUND"))
        for (id in listOf("0", "-1", "abc")) {
            detail(id).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        }
        mvc.perform(get("/api/admin/generations/7")).andExpect(status().isUnauthorized)
    }

    test("저장소 장애는 내부 원인을 노출하지 않고 고정 500 코드를 반환한다") {
        val body = mvc.perform(get("/api/admin/generations").header(HttpHeaders.AUTHORIZATION, "Bearer staff-token"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("GENERATION_QUERY_FAILED"))
            .andExpect(jsonPath("$.message").value("Generation query failed."))
            .andReturn().response.contentAsString
        check("private database detail" !in body)
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AdminGenerationListControllerTestConfiguration {
    @Bean fun detail() = GetAdminGenerationDetail(
        { id -> if (id.value == 7L) Generation(id, 29, "29기", LocalDate.parse("2026-11-14"), LocalDate.parse("2026-12-12")) else null },
        Clock.fixed(Instant.parse("2026-12-11T15:00:00Z"), ZoneOffset.UTC),
    )
    @Bean fun useCase() = ListAdminGenerationsUseCase {
        throw AdminGenerationQueryFailedException(IllegalStateException("private database detail"))
    }
    @Bean fun staffAuthentication() = StaffAccessTokenAuthenticationPort { token -> StaffId(1).takeIf { token == "staff-token" } }
    @Bean fun staffAuthenticationFilter(port: StaffAccessTokenAuthenticationPort) = StaffAuthenticationFilter(port)
}
