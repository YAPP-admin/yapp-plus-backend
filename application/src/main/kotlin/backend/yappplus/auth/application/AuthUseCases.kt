package backend.yappplus.auth.application

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalQueryPort
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.UserName
import java.net.URI
import java.time.Clock

data class AuthenticateNativeCommand(val credential: NativeOidcCredential)
data class AuthenticateHandoffCommand(val code: String)
data class RegisterUserCommand(val registrationToken: String, val name: String, val phoneNumber: String)
data class RenewSessionCommand(val refreshToken: String)
data class RevokeSessionCommand(val refreshToken: String)

sealed interface AuthenticationResult {
    data class SignedIn(val user: UserRecord, val session: SessionTokens, val reviewStatus: MemberReviewStatus? = null) : AuthenticationResult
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
    private val registrationCompletionPort: RegistrationCompletionPort,
    private val sessionPort: SessionPort,
    private val clock: Clock,
    private val memberApprovalQuery: MemberApprovalQueryPort,
    private val registrationTokenTtlSeconds: Long = 600,
    private val authenticationDecisionPort: AuthenticationDecisionPort? = null,
    private val handoffAuthenticationPort: HandoffAuthenticationPort? = null,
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
        handoffAuthenticationPort?.let { return it.authenticate(command.code, now, registrationTokenTtlSeconds) }
        return authenticate(oidcPort.consumeMobileHandoff(command.code), now)
    }

    fun register(command: RegisterUserCommand): AuthenticationResult.SignedIn {
        val now = clock.instant()
        val name = try {
            UserName(command.name)
        } catch (_: IllegalArgumentException) {
            throw InvalidRegistrationFieldException("name", if (command.name.isBlank()) "REQUIRED" else "TOO_LONG")
        }
        val phoneNumber = try {
            PhoneNumber(command.phoneNumber)
        } catch (_: IllegalArgumentException) {
            throw InvalidRegistrationFieldException("phoneNumber", "INVALID_FORMAT")
        }
        val completion = registrationCompletionPort.complete(command.registrationToken, name.value, phoneNumber.value, now)
        return AuthenticationResult.SignedIn(completion.user, completion.session, completion.reviewStatus)
    }

    fun renew(command: RenewSessionCommand): SessionTokens = sessionPort.renew(command.refreshToken, clock.instant())

    fun revoke(command: RevokeSessionCommand) {
        sessionPort.revoke(command.refreshToken, clock.instant())
    }

    private fun authenticate(identity: OidcIdentity, now: java.time.Instant): AuthenticationResult {
        authenticationDecisionPort?.let { return it.authenticate(identity, now, registrationTokenTtlSeconds) }
        val user = userPort.find(identity.provider, identity.subject)
        return if (user == null) {
            AuthenticationResult.SignupRequired(
                registrationTokenPort.issue(identity, now.plusSeconds(registrationTokenTtlSeconds)),
            )
        } else {
            val reviewStatus = memberApprovalQuery.findReviewStatus(UserId(user.id))
            AuthenticationResult.SignedIn(user, sessionPort.issue(user.id, now), reviewStatus)
        }
    }
}
