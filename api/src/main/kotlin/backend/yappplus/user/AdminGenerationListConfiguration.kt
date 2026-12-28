package backend.yappplus.user

import backend.yappplus.user.application.AdminGenerationDetailPort
import backend.yappplus.user.application.GetAdminGenerationDetail
import backend.yappplus.user.application.AdminGenerationListPort
import java.time.Clock
import backend.yappplus.user.application.AdminGenerationListService
import backend.yappplus.user.application.ListAdminGenerationsUseCase
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class AdminGenerationListConfiguration {
    @Bean
    fun listAdminGenerationsUseCase(port: AdminGenerationListPort): ListAdminGenerationsUseCase =
        AdminGenerationListService(port)

    @Bean
    fun getAdminGenerationDetail(port: AdminGenerationDetailPort, clock: Clock) = GetAdminGenerationDetail(port, clock)
}
