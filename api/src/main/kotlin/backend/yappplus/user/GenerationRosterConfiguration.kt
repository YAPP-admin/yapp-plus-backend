package backend.yappplus.user

import backend.yappplus.user.application.GenerationRosterRegistrationPort
import backend.yappplus.user.application.GenerationRosterRegistrationService
import backend.yappplus.user.application.RegisterGenerationRosterUseCase
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class GenerationRosterConfiguration {
    @Bean
    @ConditionalOnBean(GenerationRosterRegistrationPort::class)
    fun registerGenerationRosterUseCase(port: GenerationRosterRegistrationPort): RegisterGenerationRosterUseCase =
        GenerationRosterRegistrationService(port)
}
