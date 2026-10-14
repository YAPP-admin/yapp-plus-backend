package backend.yappplus.auth

import backend.yappplus.auth.application.AuthService
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.AuthenticateHandoffCommand
import backend.yappplus.auth.application.AuthenticateNativeCommand
import backend.yappplus.auth.application.BrowserCallback
import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.OidcAuthorizationException
import backend.yappplus.auth.application.RegisterUserCommand
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RenewSessionCommand
import backend.yappplus.auth.application.RevokeSessionCommand
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.UserAlreadyExistsException
import backend.yappplus.user.OidcProvider
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.CookieValue
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.Duration

data class KakaoNativeAuthenticationRequest(
    val idToken: String,
    val nonce: String,
)

data class AppleNativeAuthenticationRequest(
    val idToken: String,
    val authorizationCode: String,
    val nonce: String,
)

data class MobileHandoffRequest(val code: String)

data class RegisterUserRequest(
    val registrationToken: String? = null,
    val name: String,
    val phoneNumber: String,
)

data class RenewSessionRequest(val refreshToken: String? = null)

data class AuthenticationResponse(
    val result: String,
    val user: UserResponse? = null,
    val session: SessionResponse? = null,
    val registrationToken: String? = null,
    val expiresIn: Long? = null,
)

data class UserResponse(
    val id: Long,
    val name: String,
    val phoneNumber: String,
)

data class SessionResponse(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresIn: Long,
)

@RestController
@RequestMapping("/api")
class AuthController(
    private val authService: AuthService,
    private val authProperties: ApiAuthProperties,
    private val clientProperties: ApiClientProperties,
) {
    @PostMapping("/auth/oidc/kakao/native-authentications")
    fun authenticateKakao(@RequestBody request: KakaoNativeAuthenticationRequest): AuthenticationResponse =
        authService.authenticateNative(
            AuthenticateNativeCommand(
                NativeOidcCredential(OidcProvider.KAKAO, request.idToken, null, request.nonce),
            ),
        ).toResponse()

    @PostMapping("/auth/oidc/apple/native-authentications")
    fun authenticateApple(@RequestBody request: AppleNativeAuthenticationRequest): AuthenticationResponse =
        authService.authenticateNative(
            AuthenticateNativeCommand(
                NativeOidcCredential(OidcProvider.APPLE, request.idToken, request.authorizationCode, request.nonce),
            ),
        ).toResponse()

    @GetMapping("/auth/oidc/kakao/authorization-requests")
    fun startKakaoAuthorization(): ResponseEntity<Void> = redirect(
        authService.startBrowser(OidcProvider.KAKAO, ClientType.WEB).redirectUri,
    )

    @GetMapping("/auth/oidc/apple/authorization-requests")
    fun startAppleAuthorization(@RequestParam client: ClientType): ResponseEntity<Void> = redirect(
        authService.startBrowser(OidcProvider.APPLE, client).redirectUri,
    )

    @GetMapping("/auth/oidc/kakao/callback")
    fun completeKakaoAuthorization(
        @RequestParam code: String,
        @RequestParam state: String,
        response: HttpServletResponse,
    ): ResponseEntity<Void> = completeBrowser(
        authService.completeBrowser(BrowserCallback(OidcProvider.KAKAO, code, null, state)),
        response,
    )

    @PostMapping("/auth/oidc/apple/callback")
    fun completeAppleAuthorization(
        @RequestParam("code") code: String,
        @RequestParam("id_token", required = false) idToken: String?,
        @RequestParam state: String,
        response: HttpServletResponse,
    ): ResponseEntity<Void> = completeBrowser(
        authService.completeBrowser(BrowserCallback(OidcProvider.APPLE, code, idToken, state)),
        response,
    )

    @PostMapping("/auth/oidc/mobile-handoffs")
    fun consumeHandoff(@RequestBody request: MobileHandoffRequest): AuthenticationResponse =
        authService.authenticateHandoff(AuthenticateHandoffCommand(request.code)).toResponse()

    @PostMapping("/users")
    fun register(
        @RequestBody request: RegisterUserRequest,
        @CookieValue(name = "\${yappplus.auth.cookie.registration-name}", required = false) registrationCookie: String?,
        response: HttpServletResponse,
    ): AuthenticationResponse {
        val token = request.registrationToken ?: registrationCookie
            ?: throw OidcAuthenticationException("Registration token is required.")
        val result = authService.register(RegisterUserCommand(token, request.name, request.phoneNumber))
        if (registrationCookie != null) {
            response.addHeader(
                HttpHeaders.SET_COOKIE,
                expiredCookie(authProperties.cookie.registrationName).toString(),
            )
            response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(result.session.refreshToken).toString())
            return result.toResponse(exposeRefreshToken = false)
        }
        return result.toResponse()
    }

    @PostMapping("/auth/session-renewals")
    fun renew(
        @RequestBody(required = false) request: RenewSessionRequest?,
        @CookieValue(name = "\${yappplus.auth.cookie.name}", required = false) refreshCookieValue: String?,
        response: HttpServletResponse,
    ): AuthenticationResponse {
        val refreshToken = request?.refreshToken ?: refreshCookieValue
            ?: throw OidcAuthenticationException("Refresh token is required.")
        val session = authService.renew(RenewSessionCommand(refreshToken))
        if (request?.refreshToken == null && refreshCookieValue != null) {
            response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(session.refreshToken).toString())
        }
        return AuthenticationResponse(
            result = "SIGNED_IN",
            session = session.toResponse(exposeRefreshToken = request?.refreshToken != null || refreshCookieValue == null),
        )
    }

    @DeleteMapping("/auth/sessions/current")
    fun revoke(
        @RequestBody(required = false) request: RenewSessionRequest?,
        @CookieValue(name = "\${yappplus.auth.cookie.name}", required = false) refreshCookie: String?,
        response: HttpServletResponse,
    ): ResponseEntity<Void> {
        val refreshToken = request?.refreshToken ?: refreshCookie
        if (refreshToken != null) authService.revoke(RevokeSessionCommand(refreshToken))
        if (refreshCookie != null) {
            response.addHeader(HttpHeaders.SET_COOKIE, expiredCookie(authProperties.cookie.name).toString())
        }
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(OidcAuthenticationException::class)
    fun unauthorized(exception: OidcAuthenticationException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_FAILED", exception.message))

    @ExceptionHandler(
        OidcAuthorizationException::class,
        RegistrationTokenInvalidException::class,
        SessionInvalidException::class,
    )
    fun authenticationStateInvalid(exception: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_STATE_INVALID", exception.message))

    @ExceptionHandler(UserAlreadyExistsException::class)
    fun conflict(exception: UserAlreadyExistsException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("USER_ALREADY_EXISTS", exception.message))

    @ExceptionHandler(Exception::class)
    fun invalidRequest(exception: Exception): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ErrorResponse("INVALID_REQUEST", exception.message))

    private fun completeBrowser(
        result: backend.yappplus.auth.application.BrowserAuthenticationResult,
        response: HttpServletResponse,
    ): ResponseEntity<Void> {
        val authentication = result.authentication
        if (authentication.clientType == ClientType.ANDROID) {
            val handoff = authentication.handoffCode ?: throw OidcAuthenticationException("Mobile handoff was not created.")
            return redirect(URI.create("${clientProperties.androidAuthReturnUri}?handoffCode=$handoff"))
        }
        val outcome = result.result ?: throw OidcAuthenticationException("Browser authentication result is missing.")
        val redirectPath = when (outcome) {
            is AuthenticationResult.SignedIn -> {
                response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(outcome.session.refreshToken).toString())
                "auth/callback?result=SIGNED_IN"
            }
            is AuthenticationResult.SignupRequired -> {
                response.addHeader(HttpHeaders.SET_COOKIE, registrationCookie(outcome.grant.token).toString())
                "auth/callback?result=SIGNUP_REQUIRED"
            }
        }
        return redirect(URI.create("${clientProperties.webAppOrigin}/$redirectPath"))
    }

    private fun refreshCookie(token: String): ResponseCookie = cookie(
        authProperties.cookie.name,
        token,
        Duration.ofSeconds(authProperties.token.refreshTtlSeconds),
    )

    private fun registrationCookie(token: String): ResponseCookie = cookie(
        authProperties.cookie.registrationName,
        token,
        Duration.ofSeconds(authProperties.token.registrationTtlSeconds),
    )

    private fun expiredCookie(name: String): ResponseCookie = cookie(name, "", Duration.ZERO)

    private fun cookie(name: String, value: String, maxAge: Duration): ResponseCookie = ResponseCookie.from(name, value)
        .httpOnly(true)
        .secure(authProperties.cookie.secure)
        .path("/")
        .maxAge(maxAge)
        .sameSite(authProperties.cookie.sameSite)
        .apply { if (authProperties.cookie.domain.isNotBlank()) domain(authProperties.cookie.domain) }
        .build()

    private fun redirect(uri: URI): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.FOUND).location(uri).build()
}

data class ErrorResponse(val code: String, val message: String?)

private fun AuthenticationResult.toResponse(exposeRefreshToken: Boolean = true): AuthenticationResponse = when (this) {
    is AuthenticationResult.SignedIn -> AuthenticationResponse(
        result = "SIGNED_IN",
        user = UserResponse(user.id, user.name, user.phoneNumber),
        session = session.toResponse(exposeRefreshToken),
    )
    is AuthenticationResult.SignupRequired -> AuthenticationResponse(
        result = "SIGNUP_REQUIRED",
        registrationToken = grant.token,
        expiresIn = Duration.between(java.time.Instant.now(), grant.expiresAt).seconds,
    )
}

private fun backend.yappplus.auth.application.SessionTokens.toResponse(exposeRefreshToken: Boolean = true): SessionResponse = SessionResponse(
    accessToken = accessToken,
    refreshToken = refreshToken.takeIf { exposeRefreshToken },
    expiresIn = Duration.between(java.time.Instant.now(), accessExpiresAt).seconds,
)
