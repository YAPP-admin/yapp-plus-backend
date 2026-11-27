package backend.yappplus.auth.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "yappplus.oidc")
class OidcProperties {
    var enabled: Boolean = true
    var kakao: Kakao = Kakao()
    var apple: Apple = Apple()
    var google: Google = Google()
    var authorizationAttemptTtlSeconds: Long = 300
    var mobileHandoffTtlSeconds: Long = 60

    class Kakao {
        var nativeAppKey: String = ""
        var restApiKey: String = ""
        var clientSecret: String = ""
        var redirectUri: String = ""
    }

    class Apple {
        var enabled: Boolean = false
        var browserEnabled: Boolean = false
        var notificationEnabled: Boolean = false
        var revokeWorkerEnabled: Boolean = false
        var revokeSchedulingConfigured: Boolean = false
        var privateKeySecretArn: String = ""
        var credentialKmsKeyArn: String = ""
        var teamId: String = ""
        var keyId: String = ""
        var iosClientId: String = ""
        var serviceId: String = ""
        var redirectUri: String = ""
    }

    class Google {
        var webClientId: String = ""
        var webClientSecret: String = ""
        var redirectUri: String = ""
    }
}

@ConfigurationProperties(prefix = "yappplus.auth.token")
class AuthTokenProperties {
    var accessTtlSeconds: Long = 3_600
    var refreshTtlSeconds: Long = 2_592_000
}
