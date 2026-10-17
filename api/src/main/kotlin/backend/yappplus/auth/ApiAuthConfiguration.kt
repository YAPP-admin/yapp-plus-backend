package backend.yappplus.auth

import backend.yappplus.auth.application.AuthService
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.member.MemberAuthenticationInterceptor
import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.member.application.GenerationStaffManagementPort
import backend.yappplus.member.application.GenerationStaffManagementService
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Clock

@ConfigurationProperties(prefix = "yappplus.auth")
class ApiAuthProperties {
    var token: Token = Token()
    var cookie: Cookie = Cookie()

    class Token {
        var registrationTtlSeconds: Long = 600
        var refreshTtlSeconds: Long = 2_592_000
    }

    class Cookie {
        var name: String = "yapp_refresh_token"
        var registrationName: String = "yapp_registration_token"
        var domain: String = ""
        var secure: Boolean = false
        var sameSite: String = "LAX"
    }
}

@ConfigurationProperties(prefix = "yappplus.client")
class ApiClientProperties {
    var webAppOrigin: String = ""
    var corsAllowedOrigins: String = ""
    var androidAuthReturnUri: String = ""
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ApiAuthProperties::class, ApiClientProperties::class)
class AuthConfiguration {
    @Bean
    fun authService(
        oidcPort: OidcPort,
        userPort: UserPort,
        registrationTokenPort: RegistrationTokenPort,
        sessionPort: SessionPort,
        properties: ApiAuthProperties,
    ): AuthService = AuthService(
        oidcPort = oidcPort,
        userPort = userPort,
        registrationTokenPort = registrationTokenPort,
        sessionPort = sessionPort,
        clock = Clock.systemUTC(),
        registrationTokenTtlSeconds = properties.token.registrationTtlSeconds,
    )

    @Bean
    fun memberApprovalService(
        memberApprovalPort: MemberApprovalPort,
    ): MemberApprovalService = MemberApprovalService(memberApprovalPort, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(GenerationStaffManagementPort::class)
    fun generationStaffManagementService(
        port: GenerationStaffManagementPort,
    ): GenerationStaffManagementService = GenerationStaffManagementService(port, Clock.systemUTC())

    @Bean
    fun memberAuthenticationInterceptor(
        adminAccessPort: AdminAccessPort,
    ): MemberAuthenticationInterceptor = MemberAuthenticationInterceptor(adminAccessPort)

    @Bean
    fun authCorsConfigurer(
        properties: ApiClientProperties,
        memberAuthenticationInterceptor: MemberAuthenticationInterceptor,
    ): WebMvcConfigurer = object : WebMvcConfigurer {
        override fun addInterceptors(registry: org.springframework.web.servlet.config.annotation.InterceptorRegistry) {
            registry.addInterceptor(memberAuthenticationInterceptor)
        }

        override fun addCorsMappings(registry: CorsRegistry) {
            registry.addMapping("/api/**")
                .allowedOrigins(
                    *properties.corsAllowedOrigins.split(',')
                        .map(String::trim)
                        .filter(String::isNotBlank)
                        .toTypedArray(),
                )
                .allowedMethods("GET", "POST", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "X-CSRF-Token")
                .allowCredentials(true)
        }
    }
}
