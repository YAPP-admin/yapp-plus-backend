package backend.yappplus.auth.application

import backend.yappplus.user.OidcProvider
import backend.yappplus.user.PhoneNumber
import java.net.URI
import java.time.Clock

data class AuthenticateNativeCommand(val credential: NativeOidcCredential)
data class AuthenticateHandoffCommand(val code: String)
data class RegisterUserCommand(val registrationToken: String, val name: String, val phoneNumber: String)
data class RenewSessionCommand(val refreshToken: String)
data class RevokeSessionCommand(val refreshToken: String)

sealed interface AuthenticationResult {
    data class SignedIn(val user: UserRecord, val session: SessionTokens) : AuthenticationResult
    data class SignupRequired(val grant: RegistrationGrant) : AuthenticationResult
}

data class BrowserAuthenticationResult(
    val authentication: BrowserAuthentication,
    val result: AuthenticationResult?,
)

class AuthService(
    private val oidcPort: OidcPort,
    private val userPort: UserPort,
    private val registrationTokenPort: RegistrationTokenPort,
    private val sessionPort: SessionPort,
    private val clock: Clock,
    private val registrationTokenTtlSeconds: Long = 600,
) {
    fun authenticateNative(command: AuthenticateNativeCommand): AuthenticationResult {
        val now = clock.instant()
        return authenticate(oidcPort.verifyNative(command.credential), now)
    }

    fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization =
        oidcPort.startBrowser(provider, clientType)

    fun completeBrowser(callback: BrowserCallback): BrowserAuthenticationResult {
        val now = clock.instant()
        val authentication = oidcPort.completeBrowser(callback)
        return BrowserAuthenticationResult(
            authentication = authentication,
            result = authentication.clientType.takeIf { it == ClientType.WEB }?.let {
                authenticate(authentication.identity, now)
            },
        )
    }

    fun authenticateHandoff(command: AuthenticateHandoffCommand): AuthenticationResult {
        val now = clock.instant()
        return authenticate(oidcPort.consumeMobileHandoff(command.code), now)
    }

    fun register(command: RegisterUserCommand): AuthenticationResult.SignedIn {
        val now = clock.instant()
        val identity = registrationTokenPort.consume(command.registrationToken, now)
        val phoneNumber = PhoneNumber(command.phoneNumber)
        val user = userPort.create(command.name, phoneNumber.value, identity)
        return AuthenticationResult.SignedIn(user, sessionPort.issue(user.id, now))
    }

    fun renew(command: RenewSessionCommand): SessionTokens = sessionPort.renew(command.refreshToken, clock.instant())

    fun revoke(command: RevokeSessionCommand) {
        sessionPort.revoke(command.refreshToken, clock.instant())
    }

    private fun authenticate(identity: OidcIdentity, now: java.time.Instant): AuthenticationResult {
        val user = userPort.find(identity.provider, identity.subject)
        return if (user == null) {
            AuthenticationResult.SignupRequired(
                registrationTokenPort.issue(identity, now.plusSeconds(registrationTokenTtlSeconds)),
            )
        } else {
            AuthenticationResult.SignedIn(user, sessionPort.issue(user.id, now))
        }
    }
}
