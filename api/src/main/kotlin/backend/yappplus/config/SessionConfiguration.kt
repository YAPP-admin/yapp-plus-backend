package backend.yappplus.config

import backend.yappplus.session.SessionId
import org.springframework.beans.factory.annotation.Value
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
        @Value("\${ENVIRONMENT:local}") environment: String,
        @Value("\${DEV_QA_CURRENT_WEEK_SESSION_ID:0}") qaSessionId: Long,
    ): CurrentWeekSessionService {
        require(qaSessionId >= 0) { "QA session ID must be zero or positive." }
        val override = qaSessionId.takeIf { environment == "dev" && it > 0 }?.let(::SessionId)
        return CurrentWeekSessionService(currentWeekSessionQueryPort, clock, override)
    }

    @Bean
    fun currentGenerationSessionsService(
        currentGenerationSessionsQueryPort: CurrentGenerationSessionsQueryPort,
        clock: Clock,
    ): CurrentGenerationSessionsService = CurrentGenerationSessionsService(currentGenerationSessionsQueryPort, clock)
}
