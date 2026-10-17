package backend.yappplus.auth.application

import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import java.net.URI
import java.time.Instant

data class OidcIdentity(
    val provider: OidcProvider,
    val subject: String,
    val email: String?,
)

data class NativeOidcCredential(
    val provider: OidcProvider,
    val idToken: String,
    val authorizationCode: String?,
    val rawNonce: String,
)

data class BrowserAuthorization(
    val redirectUri: URI,
    val state: String,
)

data class BrowserCallback(
    val provider: OidcProvider,
    val code: String,
    val idToken: String?,
    val state: String,
)

interface OidcPort {
    fun verifyNative(credential: NativeOidcCredential): OidcIdentity
    fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization
    fun completeBrowser(callback: BrowserCallback): BrowserAuthentication
    fun consumeMobileHandoff(code: String): OidcIdentity
}

data class BrowserAuthentication(
    val identity: OidcIdentity,
    val clientType: ClientType,
    val handoffCode: String? = null,
)

enum class ClientType {
    WEB,
    ANDROID,
}

data class UserRecord(
    val id: Long,
    val name: String,
    val phoneNumber: String,
    val provider: OidcProvider,
    val subject: String,
    val email: String?,
)

interface UserPort {
    fun find(provider: OidcProvider, subject: String): UserRecord?
    fun create(name: String, phoneNumber: String, identity: OidcIdentity): UserRecord
}

data class RegistrationGrant(
    val token: String,
    val identity: OidcIdentity,
    val expiresAt: Instant,
)

interface RegistrationTokenPort {
    fun issue(identity: OidcIdentity, expiresAt: Instant): RegistrationGrant
    fun consume(token: String, now: Instant): OidcIdentity
}

data class SessionTokens(
    val accessToken: String,
    val refreshToken: String,
    val accessExpiresAt: Instant,
    val refreshExpiresAt: Instant,
)

interface SessionPort {
    fun issue(userId: Long, now: Instant): SessionTokens
    fun renew(refreshToken: String, now: Instant): SessionTokens
    fun revoke(refreshToken: String, now: Instant)
}

fun interface AccessTokenAuthenticationPort {
    fun authenticate(accessToken: String, now: Instant): UserId?
}

interface RandomTokenGenerator {
    fun generate(): String
}

class OidcAuthenticationException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class RegistrationTokenInvalidException : RuntimeException("Registration token is invalid or expired.")
class UserAlreadyExistsException : RuntimeException("A user with the same identity or phone number already exists.")
class SessionInvalidException : RuntimeException("Session is invalid or expired.")
class OidcAuthorizationException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
