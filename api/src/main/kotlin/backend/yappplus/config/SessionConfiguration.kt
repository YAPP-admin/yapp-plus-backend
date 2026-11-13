package backend.yappplus.config

import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionManagementService
import backend.yappplus.session.application.SessionTransactionRunner
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.CurrentWeekSessionService
import backend.yappplus.session.application.CurrentGenerationSessionsQueryPort
import backend.yappplus.session.application.CurrentGenerationSessionsService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class SessionConfiguration {
    @Bean
    fun sessionManagementService(
        sessionManagementPort: SessionManagementPort,
        sessionTransactionRunner: SessionTransactionRunner,
    ): SessionManagementService = SessionManagementService(sessionManagementPort, sessionTransactionRunner)

    @Bean
    fun currentWeekSessionService(
        currentWeekSessionQueryPort: CurrentWeekSessionQueryPort,
        clock: Clock,
    ): CurrentWeekSessionService = CurrentWeekSessionService(currentWeekSessionQueryPort, clock)

    @Bean
    fun currentGenerationSessionsService(
        currentGenerationSessionsQueryPort: CurrentGenerationSessionsQueryPort,
        clock: Clock,
    ): CurrentGenerationSessionsService = CurrentGenerationSessionsService(currentGenerationSessionsQueryPort, clock)
}
