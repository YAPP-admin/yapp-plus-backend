package backend.yappplus.auth

import backend.yappplus.user.application.MemberApprovalQueryPort
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.auth.application.AuthService
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.HandoffAuthenticationPort
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.member.application.AdminMemberManagementPort
import backend.yappplus.member.application.AdminMemberManagementService
import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginPort
import backend.yappplus.staff.application.StaffSessionPort
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.core.Ordered
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.springframework.web.filter.CorsFilter
import java.time.Clock
import backend.yappplus.team.application.TeamManagementPort
import backend.yappplus.team.application.TeamManagementService
import backend.yappplus.post.application.AdminPostPort
import backend.yappplus.post.application.AdminPostService
import backend.yappplus.post.application.PostImageKeyGenerator
import backend.yappplus.post.application.PostImageStoragePort
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.post.application.UserPostAcknowledgementPort
import backend.yappplus.post.application.UserPostAcknowledgementService
import backend.yappplus.post.application.UserPostService
import org.springframework.beans.factory.ObjectProvider
import backend.yappplus.user.application.UserWithdrawalPort
import backend.yappplus.user.application.UserWithdrawalService
import backend.yappplus.user.application.UserProfileQueryPort
import backend.yappplus.user.application.UserProfileService
import backend.yappplus.user.application.FindUserProfileUseCase
import backend.yappplus.user.application.RetainedHistoryPort
import backend.yappplus.user.application.RetainedHistoryService
import backend.yappplus.notification.application.NotificationPort
import backend.yappplus.notification.application.NotificationService
import backend.yappplus.notification.application.PushSenderPort
import backend.yappplus.notification.application.NotificationHistoryReadPort
import backend.yappplus.notification.application.NotificationHistoryService
import backend.yappplus.post.application.PostPushDispatchPort
import backend.yappplus.post.application.PostPushSenderPort
import backend.yappplus.post.application.PostPushService
import backend.yappplus.notification.application.UserNotificationListPort
import backend.yappplus.notification.application.UserNotificationListService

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
    @ConditionalOnBean(UserProfileQueryPort::class)
    fun findUserProfileUseCase(port: UserProfileQueryPort, clock: Clock): FindUserProfileUseCase =
        UserProfileService(port, clock)

    @Bean
    @ConditionalOnBean(AdminMemberManagementPort::class)
    fun adminMemberManagementService(port: AdminMemberManagementPort): AdminMemberManagementService =
        AdminMemberManagementService(port)

    @Bean
    @ConditionalOnBean(RetainedHistoryPort::class)
    fun retainedHistoryService(port: RetainedHistoryPort): RetainedHistoryService = RetainedHistoryService(port)

    @Bean
    @ConditionalOnBean(UserWithdrawalPort::class)
    fun userWithdrawalService(port: UserWithdrawalPort): UserWithdrawalService =
        UserWithdrawalService(port, Clock.systemUTC())

    @Bean
    fun authService(
        oidcPort: OidcPort,
        userPort: UserPort,
        registrationTokenPort: RegistrationTokenPort,
        registrationCompletionPort: RegistrationCompletionPort,
        sessionPort: SessionPort,
        memberApprovalQuery: MemberApprovalQueryPort,
        authenticationDecisionPort: AuthenticationDecisionPort,
        handoffAuthenticationPort: ObjectProvider<HandoffAuthenticationPort>,
        properties: ApiAuthProperties,
    ): AuthService = AuthService(
        oidcPort = oidcPort,
        userPort = userPort,
        registrationTokenPort = registrationTokenPort,
        registrationCompletionPort = registrationCompletionPort,
        sessionPort = sessionPort,
        clock = Clock.systemUTC(),
        memberApprovalQuery = memberApprovalQuery,
        registrationTokenTtlSeconds = properties.token.registrationTtlSeconds,
        authenticationDecisionPort = authenticationDecisionPort,
        handoffAuthenticationPort = handoffAuthenticationPort.getIfAvailable(),
    )

    @Bean
    fun memberApprovalService(
        memberApprovalPort: MemberApprovalPort,
    ): MemberApprovalService = MemberApprovalService(memberApprovalPort, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(TeamManagementPort::class)
    fun teamManagementService(port: TeamManagementPort): TeamManagementService = TeamManagementService(port)

    @Bean
    @ConditionalOnBean(AdminPostPort::class, PostImageStoragePort::class, PostImageKeyGenerator::class)
    fun adminPostService(
        port: AdminPostPort,
        storage: PostImageStoragePort,
        imageKeyGenerator: PostImageKeyGenerator,
    ): AdminPostService = AdminPostService(port, storage, imageKeyGenerator, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(UserPostAccessPort::class, PostImageStoragePort::class)
    fun userPostService(port: UserPostAccessPort, storage: PostImageStoragePort): UserPostService =
        UserPostService(port, storage, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(UserPostAcknowledgementPort::class)
    fun userPostAcknowledgementService(port: UserPostAcknowledgementPort): UserPostAcknowledgementService =
        UserPostAcknowledgementService(port)

    @Bean
    @ConditionalOnBean(StaffLoginPort::class, StaffSessionPort::class)
    fun staffAuthenticationService(
        loginPort: StaffLoginPort,
        sessionPort: StaffSessionPort,
    ): StaffAuthenticationService = StaffAuthenticationService(loginPort, sessionPort, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(NotificationPort::class, PushSenderPort::class)
    fun notificationService(port: NotificationPort, sender: PushSenderPort): NotificationService =
        NotificationService(port, sender, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(PostPushDispatchPort::class, PostPushSenderPort::class)
    fun postPushService(port: PostPushDispatchPort, sender: PostPushSenderPort): PostPushService =
        PostPushService(port, sender, Clock.systemUTC())

    @Bean
    @ConditionalOnBean(NotificationHistoryReadPort::class)
    fun notificationHistoryService(port: NotificationHistoryReadPort): NotificationHistoryService = NotificationHistoryService(port)

    @Bean
    @ConditionalOnBean(UserNotificationListPort::class)
    fun userNotificationListService(port: UserNotificationListPort): UserNotificationListService =
        UserNotificationListService(port)

    @Bean
    @ConditionalOnBean(StaffAccessTokenAuthenticationPort::class)
    fun staffAuthenticationFilter(
        authenticationPort: StaffAccessTokenAuthenticationPort,
    ): StaffAuthenticationFilter = StaffAuthenticationFilter(authenticationPort)

    @Bean
    fun memberApprovalAccessService(port: MemberApprovalQueryPort): MemberApprovalAccessService = MemberApprovalAccessService(port)

    @Bean
    @ConditionalOnBean(AccessTokenAuthenticationPort::class)
    fun userAuthenticationFilter(
        accessTokenAuthenticationPort: AccessTokenAuthenticationPort,
        clock: Clock,
        approval: MemberApprovalAccessService,
    ): UserAuthenticationFilter = UserAuthenticationFilter(accessTokenAuthenticationPort, clock, approval)

    @Bean
    fun apiCorsFilter(properties: ApiClientProperties): FilterRegistrationBean<CorsFilter> {
        val cors = CorsConfiguration().apply {
            allowedOrigins = properties.corsAllowedOrigins.split(',').map(String::trim).filter(String::isNotBlank)
            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            allowedHeaders = listOf("Authorization", "Content-Type", "X-CSRF-Token", "Idempotency-Key")
            allowCredentials = true
            maxAge = 1800L
        }
        val source = UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/api/**", cors)
        }
        return FilterRegistrationBean(CorsFilter(source)).apply {
            setName("apiCorsFilter")
            addUrlPatterns("/api/*")
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }
}
