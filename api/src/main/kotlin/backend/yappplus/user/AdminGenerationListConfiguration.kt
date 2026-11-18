package backend.yappplus.user

import backend.yappplus.user.application.AdminGenerationListPort
import backend.yappplus.user.application.AdminGenerationListService
import backend.yappplus.user.application.ListAdminGenerationsUseCase
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class AdminGenerationListConfiguration {
    @Bean
    fun listAdminGenerationsUseCase(port: AdminGenerationListPort): ListAdminGenerationsUseCase =
        AdminGenerationListService(port)
}
