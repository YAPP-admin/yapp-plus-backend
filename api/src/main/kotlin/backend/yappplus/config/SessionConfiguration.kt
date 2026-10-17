package backend.yappplus.config

import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionManagementService
import backend.yappplus.session.application.SessionTransactionRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StaffSessionProperties::class)
class SessionConfiguration {
    @Bean
    fun sessionManagementService(
        sessionManagementPort: SessionManagementPort,
        sessionTransactionRunner: SessionTransactionRunner,
    ): SessionManagementService = SessionManagementService(sessionManagementPort, sessionTransactionRunner)
}

@ConfigurationProperties(prefix = "yappplus.staff.session")
class StaffSessionProperties {
    var writeEnabled: Boolean = false
}
