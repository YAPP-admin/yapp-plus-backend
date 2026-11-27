package backend.yappplus.auth

import backend.yappplus.auth.application.AuthService
import backend.yappplus.auth.application.AppleRevokePendingException
import backend.yappplus.auth.application.AppleLifecycleUnavailableException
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
import backend.yappplus.auth.application.PhoneNumberAlreadyExistsException
import backend.yappplus.auth.application.OidcIdentityAlreadyExistsException
import backend.yappplus.auth.application.UserRegistrationPersistenceException
import backend.yappplus.auth.application.InvalidRegistrationFieldException
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.UserName
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.parameters.RequestBody as OpenApiRequestBody
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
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
import tools.jackson.databind.JsonNode

data class KakaoNativeAuthenticationRequest(
    @field:Schema(description = "Kakao OIDC ID Token", example = "<kakao-id-token>")
    val idToken: String,
    @field:Schema(description = "클라이언트가 OIDC 요청에 사용한 원본 nonce", example = "<raw-nonce>")
    val nonce: String,
)

data class GoogleNativeAuthenticationRequest(
    @field:Schema(description = "Google OIDC ID Token", example = "<google-id-token>")
    val idToken: String,
    @field:Schema(description = "Google 로그인 요청에 사용한 원본 nonce. Google SDK에는 SHA-256 소문자 16진수 해시값을 전달한다.", example = "<raw-nonce>")
    val nonce: String,
)

data class AppleNativeAuthenticationRequest(
    @field:Schema(description = "Apple OIDC ID Token", example = "<apple-id-token>")
    val idToken: String,
    @field:Schema(description = "Apple authorization code", example = "<apple-authorization-code>")
    val authorizationCode: String,
    @field:Schema(description = "클라이언트가 OIDC 요청에 사용한 원본 nonce", example = "<raw-nonce>")
    val nonce: String,
)

data class AppleBrowserCallbackRequest(
    @field:Schema(description = "Apple authorization code", example = "<apple-authorization-code>")
    val code: String,
    @field:Schema(name = "id_token", description = "Apple form_post ID Token", example = "<apple-id-token>", nullable = true)
    val idToken: String? = null,
    @field:Schema(description = "로그인 시작 시 서버가 발급한 일회용 state", example = "<oidc-state>")
    val state: String,
)

data class MobileHandoffRequest(
    @field:Schema(description = "Android browser callback에서 발급된 일회용 handoff code", example = "<handoff-code>")
    val code: String,
)

data class RegisterUserRequest(
    @field:Schema(
        description = "Native 가입 흐름의 일회용 가입 토큰. Web은 HttpOnly 가입 쿠키를 사용할 수 있다.",
        example = "<registration-token>",
        nullable = true,
    )
    val registrationToken: String? = null,
    @field:Schema(description = "사용자 이름", example = "홍길동")
    val name: String,
    @field:Schema(description = "E.164 형식 전화번호", example = "+821012345678")
    val phoneNumber: String,
)

data class RenewSessionRequest(
    @field:Schema(
        description = "Native 클라이언트의 refresh token. Web은 HttpOnly refresh cookie를 사용할 수 있다.",
        example = "<refresh-token>",
        nullable = true,
    )
    val refreshToken: String? = null,
)

data class AuthenticationResponse(
    @field:Schema(
        description = "인증 결과",
        allowableValues = ["SIGNED_IN", "SIGNUP_REQUIRED"],
        example = "SIGNED_IN",
    )
    val result: String,
    @field:Schema(description = "SIGNED_IN일 때의 사용자", nullable = true)
    val user: UserResponse? = null,
    @field:Schema(description = "SIGNED_IN일 때의 세션", nullable = true)
    val session: AuthSessionResponse? = null,
    @field:Schema(
        description = "SIGNUP_REQUIRED일 때의 일회용 가입 토큰. Web에서는 HttpOnly cookie로 전달될 수 있다.",
        example = "<registration-token>",
        nullable = true,
    )
    val registrationToken: String? = null,
    @field:Schema(description = "SIGNUP_REQUIRED 가입 토큰 만료까지 남은 초", example = "600", nullable = true)
    val expiresIn: Long? = null,
)

data class UserResponse(
    @field:Schema(description = "User 식별자", example = "1")
    val id: Long,
    @field:Schema(description = "사용자 이름", example = "홍길동")
    val name: String,
    @field:Schema(description = "E.164 형식 전화번호", example = "+821012345678")
    val phoneNumber: String,
    @field:Schema(description = "동아리원 심사 상태. Member가 없는 과거 계정은 null이며 승인으로 간주하지 않는다.", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val reviewStatus: backend.yappplus.user.MemberReviewStatus?,
)

data class AuthSessionResponse(
    @field:Schema(description = "YAPP Plus access token", example = "<access-token>")
    val accessToken: String,
    @field:Schema(
        description = "Native 응답의 refresh token. Web cookie 흐름에서는 응답 body에서 생략된다.",
        example = "<refresh-token>",
        nullable = true,
    )
    val refreshToken: String? = null,
    @field:Schema(description = "access token 만료까지 남은 초", example = "3600")
    val expiresIn: Long,
)

@RestController
@RequestMapping("/api")
@Tag(name = "Authentication")
class AuthController(
    private val authService: AuthService,
    private val authProperties: ApiAuthProperties,
    private val clientProperties: ApiClientProperties,
) {
    @Operation(
        summary = "Kakao Native OIDC 인증",
        description = "Android/iOS가 Kakao에서 받은 ID Token과 로그인 요청에 사용한 원본 nonce를 검증한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "기존 User는 SIGNED_IN, 신규 User는 SIGNUP_REQUIRED",
                content = [Content(schema = Schema(implementation = AuthenticationResponse::class))],
            ),
            ApiResponse(
                responseCode = "400",
                description = "요청 형식 또는 값이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "ID Token/nonce 검증 실패 또는 재사용된 credential",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @PostMapping("/auth/oidc/kakao/native-authentications")
    fun authenticateKakao(
        @OpenApiRequestBody(
            description = "Kakao Native OIDC credential",
            required = true,
            content = [Content(schema = Schema(implementation = KakaoNativeAuthenticationRequest::class))],
        )
        @RequestBody request: KakaoNativeAuthenticationRequest,
    ): AuthenticationResponse =
        authService.authenticateNative(
            AuthenticateNativeCommand(
                NativeOidcCredential(OidcProvider.KAKAO, request.idToken, null, request.nonce),
            ),
        ).toResponse()

    @Operation(
        summary = "Google Native OIDC 인증",
        description = "Android/iOS가 Web Client ID를 audience로 받아온 Google ID Token과 원본 nonce를 검증한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "기존 User는 SIGNED_IN, 신규 User는 SIGNUP_REQUIRED", content = [Content(schema = Schema(implementation = AuthenticationResponse::class))]),
            ApiResponse(responseCode = "400", description = "요청 형식 또는 값이 올바르지 않음", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "401", description = "ID Token/nonce 검증 실패 또는 재사용된 credential", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/auth/oidc/google/native-authentications")
    fun authenticateGoogle(
        @OpenApiRequestBody(
            description = "Google Native OIDC credential",
            required = true,
            content = [Content(schema = Schema(implementation = GoogleNativeAuthenticationRequest::class))],
        )
        @RequestBody request: GoogleNativeAuthenticationRequest,
    ): AuthenticationResponse =
        authService.authenticateNative(
            AuthenticateNativeCommand(NativeOidcCredential(OidcProvider.GOOGLE, request.idToken, null, request.nonce)),
        ).toResponse()

    @Operation(
        summary = "Apple Native OIDC 인증",
        description = "iOS가 Apple에서 받은 ID Token, authorization code와 원본 nonce를 검증한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "기존 User는 SIGNED_IN, 신규 User는 SIGNUP_REQUIRED",
                content = [Content(schema = Schema(implementation = AuthenticationResponse::class))],
            ),
            ApiResponse(
                responseCode = "400",
                description = "요청 형식 또는 값이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "ID Token/authorization code/nonce 검증 실패 또는 재사용된 credential",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(responseCode = "503", description = "APPLE_REVOKE_PENDING 또는 APPLE_UNAVAILABLE. 철회 대기 또는 Apple 계정 상태 확인 실패", headers = [Header(name = "Retry-After", description = "철회 대기일 때 재시도 권장 대기 초")], content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/auth/oidc/apple/native-authentications")
    fun authenticateApple(
        @OpenApiRequestBody(
            description = "Apple Native OIDC credential",
            required = true,
            content = [Content(schema = Schema(implementation = AppleNativeAuthenticationRequest::class))],
        )
        @RequestBody request: AppleNativeAuthenticationRequest,
    ): AuthenticationResponse =
        authService.authenticateNative(
            AuthenticateNativeCommand(
                NativeOidcCredential(OidcProvider.APPLE, request.idToken, request.authorizationCode, request.nonce),
            ),
        ).toResponse()

    @Operation(
        summary = "Kakao Web 로그인 시작",
        description = "서버가 state와 nonce를 생성·저장하고 Kakao authorization endpoint로 리다이렉트한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "302",
                description = "Kakao authorization endpoint로 리다이렉트",
                headers = [Header(name = "Location", description = "Kakao authorization URL")],
            ),
            ApiResponse(
                responseCode = "400",
                description = "OIDC authorization 요청 생성 실패",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "OIDC 로그인이 비활성화됨",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @GetMapping("/auth/oidc/kakao/authorization-requests")
    fun startKakaoAuthorization(): ResponseEntity<Void> = redirect(
        authService.startBrowser(OidcProvider.KAKAO, ClientType.WEB).redirectUri,
    )

    @Operation(
        summary = "Google Web 로그인 시작",
        description = "서버가 일회용 state, nonce와 PKCE를 저장하고 Google authorization endpoint로 리다이렉트한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "302", description = "Google authorization endpoint로 리다이렉트", headers = [Header(name = "Location", description = "Google authorization URL")]),
            ApiResponse(responseCode = "400", description = "OIDC authorization 요청 생성 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "401", description = "OIDC 로그인이 비활성화됨", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @GetMapping("/auth/oidc/google/authorization-requests")
    fun startGoogleAuthorization(): ResponseEntity<Void> = redirect(
        authService.startBrowser(OidcProvider.GOOGLE, ClientType.WEB).redirectUri,
    )

    @Operation(
        summary = "Apple Browser 로그인 시작",
        description = "Web 또는 Android browser flow를 시작하고 Apple authorization endpoint로 리다이렉트한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "302",
                description = "Apple authorization endpoint로 리다이렉트",
                headers = [Header(name = "Location", description = "Apple authorization URL")],
            ),
            ApiResponse(
                responseCode = "400",
                description = "client 값 또는 authorization 요청이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "OIDC 로그인이 비활성화됨",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(responseCode = "503", description = "APPLE_UNAVAILABLE. Apple browser 로그인이 비활성화됨", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @GetMapping("/auth/oidc/apple/authorization-requests")
    fun startAppleAuthorization(
        @Parameter(
            description = "callback 완료 후 반환할 클라이언트 유형",
            required = true,
            schema = Schema(allowableValues = ["WEB", "ANDROID"]),
        )
        @RequestParam client: ClientType,
    ): ResponseEntity<Void> = redirect(
        authService.startBrowser(OidcProvider.APPLE, client).redirectUri,
    )

    @Operation(
        summary = "Kakao Web callback 처리",
        description = "Kakao authorization code와 state를 검증한 뒤 Web 앱으로 인증 결과를 리다이렉트한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "302",
                description = "Web 앱의 auth callback으로 리다이렉트",
                headers = [
                    Header(name = "Location", description = "SIGNED_IN 또는 SIGNUP_REQUIRED 결과를 포함한 Web URL"),
                    Header(name = "Set-Cookie", description = "SIGNED_IN: 기존 registration cookie 만료와 HttpOnly refresh cookie 발급. SIGNUP_REQUIRED: HttpOnly registration cookie 발급"),
                ],
            ),
            ApiResponse(
                responseCode = "400",
                description = "callback parameter 또는 처리 결과가 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "state가 만료·사용되었거나 code/token 검증 실패",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @GetMapping("/auth/oidc/kakao/callback")
    fun completeKakaoAuthorization(
        @Parameter(description = "Kakao authorization code", required = true)
        @RequestParam code: String,
        @Parameter(description = "로그인 시작 시 서버가 발급한 일회용 state", required = true)
        @RequestParam state: String,
        response: HttpServletResponse,
    ): ResponseEntity<Void> = completeBrowser(
        authService.completeBrowser(BrowserCallback(OidcProvider.KAKAO, code, null, state)),
        response,
    )

    @Operation(
        summary = "Google Web callback 처리",
        description = "Google authorization code와 state를 검증한 뒤 Web 앱으로 인증 결과를 리다이렉트한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "302", description = "Web 앱의 auth callback으로 리다이렉트", headers = [
                Header(name = "Location", description = "SIGNED_IN 또는 SIGNUP_REQUIRED 결과를 포함한 Web URL"),
                Header(name = "Set-Cookie", description = "SIGNED_IN: 기존 registration cookie 만료와 HttpOnly refresh cookie 발급. SIGNUP_REQUIRED: HttpOnly registration cookie 발급"),
            ]),
            ApiResponse(responseCode = "400", description = "callback parameter 또는 처리 결과가 올바르지 않음", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "401", description = "state가 만료·사용되었거나 code/token 검증 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @GetMapping("/auth/oidc/google/callback")
    fun completeGoogleAuthorization(
        @Parameter(description = "Google authorization code", required = true)
        @RequestParam code: String,
        @Parameter(description = "로그인 시작 시 서버가 발급한 일회용 state", required = true)
        @RequestParam state: String,
        response: HttpServletResponse,
    ): ResponseEntity<Void> = completeBrowser(
        authService.completeBrowser(BrowserCallback(OidcProvider.GOOGLE, code, null, state)),
        response,
    )

    @Operation(
        summary = "Apple Browser callback 처리",
        description = "Apple form_post callback을 검증한 뒤 Web 앱 또는 Android custom scheme으로 리다이렉트한다.",
        requestBody = OpenApiRequestBody(
            description = "Apple application/x-www-form-urlencoded callback body",
            required = true,
            content = [
                Content(
                    mediaType = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
                    schema = Schema(implementation = AppleBrowserCallbackRequest::class),
                ),
            ],
        ),
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "302",
                description = "Web auth callback 또는 Android custom scheme으로 리다이렉트",
                headers = [
                    Header(name = "Location", description = "Web 결과 URL 또는 Android handoffCode URI"),
                    Header(name = "Set-Cookie", description = "Web SIGNED_IN: 기존 registration cookie 만료와 HttpOnly refresh cookie 발급. Web SIGNUP_REQUIRED: HttpOnly registration cookie 발급. Android: 설정 없음"),
                ],
            ),
            ApiResponse(
                responseCode = "400",
                description = "callback parameter 또는 client 반환 설정이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "state가 만료·사용되었거나 code/token 검증 실패",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(responseCode = "503", description = "APPLE_REVOKE_PENDING 또는 APPLE_UNAVAILABLE. Apple browser 비활성화·계정 상태 확인 실패 시 새 authorization 요청부터 다시 시작", headers = [Header(name = "Retry-After", description = "철회 대기일 때 재시도 권장 대기 초")], content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/auth/oidc/apple/callback")
    fun completeAppleAuthorization(
        @Parameter(hidden = true)
        @RequestParam("code") code: String,
        @Parameter(hidden = true)
        @RequestParam("id_token", required = false) idToken: String?,
        @Parameter(hidden = true)
        @RequestParam state: String,
        response: HttpServletResponse,
    ): ResponseEntity<Void> = completeBrowser(
        authService.completeBrowser(BrowserCallback(OidcProvider.APPLE, code, idToken, state)),
        response,
    )

    @Operation(
        summary = "Android OIDC handoff 소비",
        description = "Apple browser callback에서 Android로 전달된 일회용 handoff code를 소비해 로그인 또는 가입을 완료한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "기존 User는 SIGNED_IN, 신규 User는 SIGNUP_REQUIRED",
                content = [Content(schema = Schema(implementation = AuthenticationResponse::class))],
            ),
            ApiResponse(
                responseCode = "400",
                description = "요청 형식 또는 값이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "AUTHENTICATION_STATE_INVALID: handoff code 만료·재사용; AUTHENTICATION_FAILED: 이전 형식 Apple 인계 코드",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(responseCode = "503", description = "APPLE_REVOKE_PENDING 또는 APPLE_UNAVAILABLE. Apple browser 비활성화·계정 상태 확인 실패 시 새 authorization 요청부터 다시 시작", headers = [Header(name = "Retry-After", description = "철회 대기일 때 재시도 권장 대기 초")], content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/auth/oidc/mobile-handoffs")
    fun consumeHandoff(
        @OpenApiRequestBody(
            description = "Android에 전달된 일회용 handoff code",
            required = true,
            content = [Content(schema = Schema(implementation = MobileHandoffRequest::class))],
        )
        @RequestBody request: MobileHandoffRequest,
    ): AuthenticationResponse =
        authService.authenticateHandoff(AuthenticateHandoffCommand(request.code)).toResponse()

    @Operation(
        summary = "User 가입 완료",
        description = "가입 토큰 소비, User/Member 생성, 현재 활동 기수의 이름·정규화 전화번호 일치 AVAILABLE 명단 자동 승인 및 세션 저장을 한 트랜잭션으로 완료한다. 현재 기수나 일치 명단이 없으면 PENDING으로 가입한다. 입력 오류·저장 충돌·세션 저장 실패로 롤백되면 만료 전 토큰으로 재시도할 수 있다. 커밋 후 응답이 유실되면 새 OIDC 로그인으로 기존 User 세션을 발급받는다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "User 생성 및 SIGNED_IN 세션 발급. 명단 일치 시 자동 승인, 그 외 PENDING",
                content = [Content(schema = Schema(implementation = AuthenticationResponse::class))],
                headers = [Header(name = "Set-Cookie", description = "Web 가입 흐름의 HttpOnly refresh cookie")],
            ),
            ApiResponse(
                responseCode = "400",
                description = "INVALID_REQUEST. 이름·전화번호 오류는 fieldErrors(name/phoneNumber, REQUIRED/INVALID_FORMAT/TOO_LONG)에 포함",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "AUTHENTICATION_FAILED(토큰 없음) 또는 AUTHENTICATION_STATE_INVALID(만료·재사용)",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "409",
                description = "USER_ALREADY_EXISTS. 전화번호 중복은 phoneNumber/ALREADY_EXISTS fieldErrors 포함, OIDC identity 중복은 필드 오류 없음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "500",
                description = "USER_REGISTRATION_FAILED. 가입 또는 세션 저장·커밋 오류",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(responseCode = "503", description = "APPLE_REVOKE_PENDING 또는 APPLE_UNAVAILABLE. Apple 가입은 새 authorization 요청부터 다시 시작", headers = [Header(name = "Retry-After", description = "철회 대기일 때 재시도 권장 대기 초")], content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/users")
    fun register(
        @OpenApiRequestBody(
            description = "User 가입 정보. Web은 registrationToken 대신 HttpOnly cookie를 사용할 수 있다.",
            required = true,
            content = [Content(schema = Schema(implementation = RegisterUserRequest::class))],
        )
        @RequestBody request: JsonNode,
        @Parameter(
            name = "yapp_registration_token",
            description = "Web 가입 흐름의 HttpOnly registration cookie. 실제 이름은 환경 설정으로 변경될 수 있다.",
            `in` = ParameterIn.COOKIE,
            required = false,
        )
        @CookieValue(name = "\${yappplus.auth.cookie.registration-name}", required = false) registrationCookie: String?,
        response: HttpServletResponse,
    ): AuthenticationResponse {
        if (!request.isObject) throw InvalidRegistrationRequestException(emptyList())
        val bodyTokenNode = request.path("registrationToken")
        val bodyToken = when {
            bodyTokenNode.isMissingNode || bodyTokenNode.isNull -> null
            bodyTokenNode.isString -> bodyTokenNode.stringValue()
            else -> throw InvalidRegistrationRequestException(emptyList())
        }
        val token = bodyToken ?: registrationCookie
            ?: throw OidcAuthenticationException("Registration token is required.")
        val fields = request.registrationFields()
        val result = authService.register(RegisterUserCommand(token, fields.name, fields.phoneNumber))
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

    @Operation(
        summary = "세션 갱신",
        description = "refresh token을 회전시키고 새 access/refresh token을 발급한다. Web은 HttpOnly cookie를 사용할 수 있다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "새 세션 발급",
                content = [Content(schema = Schema(implementation = AuthenticationResponse::class))],
                headers = [Header(name = "Set-Cookie", description = "Web 흐름의 회전된 HttpOnly refresh cookie")],
            ),
            ApiResponse(
                responseCode = "400",
                description = "요청 형식이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "refresh token이 없거나 만료·폐기·사용됨",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @PostMapping("/auth/session-renewals")
    fun renew(
        @OpenApiRequestBody(
            description = "Native refresh token. Web cookie 흐름에서는 body를 생략할 수 있다.",
            required = false,
            content = [Content(schema = Schema(implementation = RenewSessionRequest::class))],
        )
        @RequestBody(required = false) request: RenewSessionRequest?,
        @Parameter(
            name = "yapp_refresh_token",
            description = "Web 흐름의 HttpOnly refresh cookie. 실제 이름은 환경 설정으로 변경될 수 있다.",
            `in` = ParameterIn.COOKIE,
            required = false,
        )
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

    @Operation(
        summary = "현재 세션 로그아웃",
        description = "전달된 refresh token의 세션을 폐기하고 해당 세션의 FCM 기기 등록을 해제한다. Web refresh cookie가 있으면 만료시킨다. 토큰 없이 호출해도 204를 반환하지만 기기 등록은 해제되지 않는다. Native는 refresh token을 전달해야 한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "세션 폐기 또는 멱등 로그아웃 완료"),
            ApiResponse(
                responseCode = "400",
                description = "요청 형식이 올바르지 않음",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @DeleteMapping("/auth/sessions/current")
    fun revoke(
        @OpenApiRequestBody(
            description = "Native refresh token. 해당 세션의 기기 등록을 해제하려면 전달해야 한다. Web cookie 흐름에서는 body를 생략할 수 있다.",
            required = false,
            content = [Content(schema = Schema(implementation = RenewSessionRequest::class))],
        )
        @RequestBody(required = false) request: RenewSessionRequest?,
        @Parameter(
            name = "yapp_refresh_token",
            description = "Web 흐름의 HttpOnly refresh cookie. 실제 이름은 환경 설정으로 변경될 수 있다.",
            `in` = ParameterIn.COOKIE,
            required = false,
        )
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

    @ExceptionHandler(backend.yappplus.user.application.MemberApprovalCheckUnavailableException::class)
    fun approvalCheckUnavailable(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse(ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE.name, "Member approval could not be checked."))

    @ExceptionHandler(OidcAuthenticationException::class)
    fun unauthorized(exception: OidcAuthenticationException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_FAILED", exception.message))

    @ExceptionHandler(AppleRevokePendingException::class)
    fun appleRevokePending(exception: AppleRevokePendingException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .header(HttpHeaders.RETRY_AFTER, "300")
            .body(ErrorResponse(ApiErrorCode.APPLE_REVOKE_PENDING.name, exception.message))

    @ExceptionHandler(AppleLifecycleUnavailableException::class)
    fun appleUnavailable(exception: AppleLifecycleUnavailableException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(ErrorResponse(ApiErrorCode.APPLE_UNAVAILABLE.name, exception.message))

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

    @ExceptionHandler(OidcIdentityAlreadyExistsException::class)
    fun identityConflict(exception: OidcIdentityAlreadyExistsException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("USER_ALREADY_EXISTS", exception.message))

    @ExceptionHandler(PhoneNumberAlreadyExistsException::class)
    fun phoneNumberConflict(exception: PhoneNumberAlreadyExistsException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(
            ErrorResponse(
                "USER_ALREADY_EXISTS",
                exception.message,
                listOf(RegistrationFieldError("phoneNumber", RegistrationFieldErrorCode.ALREADY_EXISTS, "이미 사용 중인 전화번호입니다.")),
            ),
        )

    @ExceptionHandler(InvalidRegistrationRequestException::class)
    fun invalidRegistration(exception: InvalidRegistrationRequestException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_REQUEST", "회원가입 요청이 올바르지 않습니다.", exception.fieldErrors))

    @ExceptionHandler(InvalidRegistrationFieldException::class)
    fun invalidRegistrationField(exception: InvalidRegistrationFieldException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(
            ErrorResponse(
                "INVALID_REQUEST",
                exception.message,
                listOf(RegistrationFieldError(exception.field, RegistrationFieldErrorCode.valueOf(exception.reason), exception.message.orEmpty())),
            ),
        )

    @ExceptionHandler(UserRegistrationPersistenceException::class)
    fun registrationFailure(exception: UserRegistrationPersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("USER_REGISTRATION_FAILED", exception.message))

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
                response.addHeader(HttpHeaders.SET_COOKIE, expiredCookie(authProperties.cookie.registrationName).toString())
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

class InvalidRegistrationRequestException(val fieldErrors: List<RegistrationFieldError>) : RuntimeException()

private data class RegistrationFields(val name: String, val phoneNumber: String)

private fun JsonNode.registrationFields(): RegistrationFields {
    val errors = mutableListOf<RegistrationFieldError>()
    val nameNode = path("name")
    val name = when {
        nameNode.isMissingNode || nameNode.isNull -> {
            errors += RegistrationFieldError("name", RegistrationFieldErrorCode.REQUIRED, "이름을 입력해 주세요.")
            null
        }
        !nameNode.isString -> {
            errors += RegistrationFieldError("name", RegistrationFieldErrorCode.INVALID_FORMAT, "이름은 문자열이어야 합니다.")
            null
        }
        else -> nameNode.stringValue().also { value ->
            when {
                value.isBlank() -> errors += RegistrationFieldError("name", RegistrationFieldErrorCode.REQUIRED, "이름을 입력해 주세요.")
                value.length > UserName.MAX_LENGTH -> errors += RegistrationFieldError("name", RegistrationFieldErrorCode.TOO_LONG, "이름은 100자 이하로 입력해 주세요.")
            }
        }
    }
    val phoneNode = path("phoneNumber")
    val phoneNumber = when {
        phoneNode.isMissingNode || phoneNode.isNull -> {
            errors += RegistrationFieldError("phoneNumber", RegistrationFieldErrorCode.REQUIRED, "전화번호를 입력해 주세요.")
            null
        }
        !phoneNode.isString -> {
            errors += RegistrationFieldError("phoneNumber", RegistrationFieldErrorCode.INVALID_FORMAT, "전화번호는 문자열이어야 합니다.")
            null
        }
        else -> phoneNode.stringValue().also { value ->
            if (runCatching { PhoneNumber(value) }.isFailure) {
                errors += RegistrationFieldError("phoneNumber", RegistrationFieldErrorCode.INVALID_FORMAT, "전화번호는 E.164 형식이어야 합니다.")
            }
        }
    }
    if (errors.isNotEmpty()) throw InvalidRegistrationRequestException(errors)
    return RegistrationFields(requireNotNull(name), requireNotNull(phoneNumber))
}

private fun AuthenticationResult.toResponse(exposeRefreshToken: Boolean = true): AuthenticationResponse = when (this) {
    is AuthenticationResult.SignedIn -> AuthenticationResponse(
        result = "SIGNED_IN",
        user = UserResponse(user.id, user.name, user.phoneNumber, reviewStatus),
        session = session.toResponse(exposeRefreshToken),
    )
    is AuthenticationResult.SignupRequired -> AuthenticationResponse(
        result = "SIGNUP_REQUIRED",
        registrationToken = grant.token,
        expiresIn = Duration.between(java.time.Instant.now(), grant.expiresAt).seconds,
    )
}

private fun backend.yappplus.auth.application.SessionTokens.toResponse(exposeRefreshToken: Boolean = true): AuthSessionResponse = AuthSessionResponse(
    accessToken = accessToken,
    refreshToken = refreshToken.takeIf { exposeRefreshToken },
    expiresIn = Duration.between(java.time.Instant.now(), accessExpiresAt).seconds,
)
