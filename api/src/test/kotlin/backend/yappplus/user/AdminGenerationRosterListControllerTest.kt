package backend.yappplus.user

import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.user.application.GenerationRosterListItem
import backend.yappplus.user.application.GenerationRosterListPage
import backend.yappplus.user.application.GenerationRosterQueryFailedException
import backend.yappplus.user.application.ListGenerationRosterUseCase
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

@WebMvcTest(controllers = [AdminGenerationRosterListController::class])
@Import(AdminGenerationRosterListControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGenerationRosterListControllerTest @Autowired constructor(private val mockMvc: MockMvc) : FunSpec({
    test("레거시 명단의 nullable 직군과 역할을 그대로 반환한다") {
        mockMvc.perform(get("/api/admin/generations/29/roster-entries")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].position").value(null))
            .andExpect(jsonPath("$.items[0].role").value(null))
            .andExpect(jsonPath("$.items[0].status").value("AVAILABLE"))
    }

    test("조회 port 실패를 공통 500 응답으로 변환한다") {
        mockMvc.perform(get("/api/admin/generations/29/roster-entries")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token").param("cursor", "fail"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("ROSTER_QUERY_FAILED"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AdminGenerationRosterListControllerTestConfiguration {
    @Bean
    fun listGenerationRosterUseCase(): ListGenerationRosterUseCase = ListGenerationRosterUseCase { generationId, cursor ->
        if (cursor == "fail") throw GenerationRosterQueryFailedException(IllegalStateException("test"))
        GenerationRosterListPage(
            listOf(GenerationRosterListItem(1, "예시 회원", "+821012345678", generationId, null, null)), null,
        )
    }

    @Bean
    fun staffAccessTokenAuthenticationPort(): StaffAccessTokenAuthenticationPort =
        StaffAccessTokenAuthenticationPort { token -> StaffId(2).takeIf { token == "valid-token" } }

    @Bean
    fun staffAuthenticationFilter(port: StaffAccessTokenAuthenticationPort) = StaffAuthenticationFilter(port)
}
