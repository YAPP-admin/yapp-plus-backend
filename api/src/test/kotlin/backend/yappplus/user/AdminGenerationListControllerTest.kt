package backend.yappplus.user

import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.user.application.AdminGenerationQueryFailedException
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
    @Bean fun useCase() = ListAdminGenerationsUseCase {
        throw AdminGenerationQueryFailedException(IllegalStateException("private database detail"))
    }
    @Bean fun staffAuthentication() = StaffAccessTokenAuthenticationPort { token -> StaffId(1).takeIf { token == "staff-token" } }
    @Bean fun staffAuthenticationFilter(port: StaffAccessTokenAuthenticationPort) = StaffAuthenticationFilter(port)
}
