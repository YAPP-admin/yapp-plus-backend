package backend.yappplus.user

import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.user.application.GenerationRosterAction
import backend.yappplus.user.application.GenerationRosterRegistrationPort
import backend.yappplus.user.application.GenerationRosterRegistrationResult
import backend.yappplus.user.application.GenerationRosterRegistrationService
import backend.yappplus.user.application.GenerationRosterRowResult
import backend.yappplus.user.application.RegisterGenerationRosterUseCase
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

@WebMvcTest(controllers = [AdminGenerationRosterController::class])
@Import(AdminGenerationRosterControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGenerationRosterControllerTest @Autowired constructor(
    private val mockMvc: MockMvc,
) : FunSpec({
    test("유효한 명단 JSON을 Staff 인증으로 일괄 등록하면 201과 행 결과를 반환한다") {
        mockMvc.perform(
            post("/api/admin/generations/29/roster-registrations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.registrationId").value(7))
            .andExpect(jsonPath("$.createdCount").value(1))
            .andExpect(jsonPath("$.rows[0].action").value("CREATED"))
    }

    test("지원하지 않는 명단 역할은 행 오류와 함께 422를 반환한다") {
        mockMvc.perform(
            post("/api/admin/generations/29/roster-registrations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody.replace("PLAYER", "ADMIN")),
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.code").value("ROSTER_VALIDATION_FAILED"))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("role"))
            .andExpect(jsonPath("$.fieldErrors[0].rowIndex").value(0))
    }

    test("Staff 인증이 없으면 명단 등록을 거절한다") {
        mockMvc.perform(
            post("/api/admin/generations/29/roster-registrations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody),
        )
            .andExpect(status().isUnauthorized)
    }
}) {
    private companion object {
        val validBody = """{"generationId":29,"entries":[{"clientRowId":"row-1","generationId":29,"name":"홍길동","phoneNumber":"010-1234-5678","position":"SERVER","role":"PLAYER"}]}"""
    }
}

@TestConfiguration(proxyBeanMethods = false)
internal class AdminGenerationRosterControllerTestConfiguration {
    @Bean
    fun useCase(): RegisterGenerationRosterUseCase = GenerationRosterRegistrationService(
        GenerationRosterRegistrationPort { batch ->
            GenerationRosterRegistrationResult(
                registrationId = 7,
                generationId = batch.generationId.value,
                rows = batch.rows.map { GenerationRosterRowResult(it.clientRowId, 3, GenerationRosterAction.CREATED) },
            )
        },
    )

    @Bean
    fun staffAccessTokenAuthenticationPort(): StaffAccessTokenAuthenticationPort =
        StaffAccessTokenAuthenticationPort { token -> StaffId(2).takeIf { token == "valid-token" } }

    @Bean
    fun staffAuthenticationFilter(port: StaffAccessTokenAuthenticationPort) = StaffAuthenticationFilter(port)
}
