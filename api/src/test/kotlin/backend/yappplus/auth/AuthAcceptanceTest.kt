package backend.yappplus.auth

import backend.yappplus.auth.application.BrowserAuthentication
import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.AppleRevokePendingException
import backend.yappplus.auth.application.AppleLifecycleUnavailableException
import backend.yappplus.auth.application.BrowserAuthorization
import backend.yappplus.auth.application.BrowserCallback
import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.application.RegistrationGrant
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.RegistrationCompletion
import backend.yappplus.auth.application.PhoneNumberAlreadyExistsException
import backend.yappplus.auth.application.OidcIdentityAlreadyExistsException
import backend.yappplus.auth.application.UserRegistrationPersistenceException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionTokens
import backend.yappplus.auth.application.UserPort
import backend.yappplus.auth.application.UserRecord
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberDetailView
import backend.yappplus.member.application.PendingMemberPage
import backend.yappplus.member.application.RosterCandidateView
import backend.yappplus.user.MemberId
import backend.yappplus.user.OidcProvider
import jakarta.servlet.http.Cookie
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@WebMvcTest(
    controllers = [AuthController::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@ApplyExtension(SpringExtension::class)
@Import(AuthConfiguration::class, StubAuthTestConfiguration::class)
internal class AuthAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val objectMapper: ObjectMapper,
    private val approval: StubApprovalQueryPort,
    private val oidcStub: StubOidcPort,
    private val userStub: StubUserPort,
    private val registrationCompletionStub: StubRegistrationCompletionPort,
) : FunSpec({
    fun issueRegistrationToken(subject: String): String {
        oidcStub.identity = OidcIdentity(OidcProvider.KAKAO, subject, null)
        val response = mockMvc.perform(
            post("/api/auth/oidc/kakao/native-authentications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"provider-id-token","nonce":"raw-nonce"}"""),
        ).andExpect(status().isOk).andReturn()
        return objectMapper.readTree(response.response.contentAsString).path("registrationToken").stringValue("")
    }

    test("네이티브 OIDC 로그인은 기존 사용자에게 세션을 반환한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "existing-subject", "existing@example.com")
        userStub.seed(identity)
        oidcStub.identity = identity

        mockMvc.perform(
            post("/api/auth/oidc/kakao/native-authentications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"provider-id-token","nonce":"raw-nonce"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNED_IN"))
            .andExpect(jsonPath("$.user.id").value(1))
            .andExpect(jsonPath("$.session.accessToken").value("access-token-1"))
    }

    test("Apple 네이티브 인증의 철회 대기만 재시도 시간을 포함한 503을 반환한다") {
        listOf(
            AppleRevokePendingException() to "APPLE_REVOKE_PENDING",
            AppleLifecycleUnavailableException() to "APPLE_UNAVAILABLE",
        ).forEach { (failure, code) ->
            oidcStub.nextFailure = failure
            val response = mockMvc.perform(
                post("/api/auth/oidc/apple/native-authentications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"idToken":"apple-id-token","authorizationCode":"apple-code","nonce":"raw-nonce"}"""),
            ).andExpect(status().isServiceUnavailable)
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.fieldErrors").doesNotExist())
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
            if (code == "APPLE_REVOKE_PENDING") {
                response.andExpect(header().string(HttpHeaders.RETRY_AFTER, "300"))
            } else {
                response.andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
            }
        }
    }

    test("가입 중 Apple 오류는 공통 오류 코드와 철회 대기 재시도 시간을 보존한다") {
        listOf(
            AppleRevokePendingException() to "APPLE_REVOKE_PENDING",
            AppleLifecycleUnavailableException() to "APPLE_UNAVAILABLE",
        ).forEach { (failure, code) ->
            val token = issueRegistrationToken("apple-error-$code")
            registrationCompletionStub.nextFailure = failure
            val response = mockMvc.perform(
                post("/api/users").contentType(MediaType.APPLICATION_JSON)
                    .content("""{"registrationToken":"$token","name":"가입 오류","phoneNumber":"+821011118003"}"""),
            ).andExpect(status().isServiceUnavailable)
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.fieldErrors").doesNotExist())
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
            if (code == "APPLE_REVOKE_PENDING") {
                response.andExpect(header().string(HttpHeaders.RETRY_AFTER, "300"))
            } else {
                response.andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
            }
        }
    }

    test("Google 네이티브 OIDC 로그인은 기존 사용자에게 세션을 반환한다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "google-subject", "google@example.com")
        userStub.seed(identity)
        oidcStub.identity = identity

        mockMvc.perform(
            post("/api/auth/oidc/google/native-authentications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"google-id-token","nonce":"raw-nonce"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNED_IN"))
            .andExpect(jsonPath("$.user.id").exists())
            .andExpect(jsonPath("$.session.accessToken").exists())
    }

    test("Google 웹 로그인 시작은 인증 제공자로 이동한다") {
        mockMvc.perform(get("/api/auth/oidc/google/authorization-requests"))
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "https://provider.example.test/authorize"))
    }

    test("Google 웹 콜백은 기존 사용자를 갱신 쿠키와 함께 리다이렉트한다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "google-web-subject", "google-web@example.com")
        userStub.seed(identity)
        oidcStub.identity = identity

        mockMvc.perform(
            get("/api/auth/oidc/google/callback")
                .queryParam("code", "provider-code")
                .queryParam("state", "state-from-provider"),
        )
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "https://web.example.test/auth/callback?result=SIGNED_IN"))
            .andExpect(cookie().exists("yapp_refresh_token"))
            .andExpect(cookie().httpOnly("yapp_refresh_token", true))
    }

    test("네이티브 OIDC 신규 사용자는 가입 토큰으로 사용자를 생성한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "new-subject", "new@example.com")
        oidcStub.identity = identity

        val signupResponse = mockMvc.perform(
            post("/api/auth/oidc/kakao/native-authentications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"provider-id-token","nonce":"raw-nonce"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNUP_REQUIRED"))
            .andReturn()

        val registrationToken = objectMapper.readTree(signupResponse.response.contentAsString)
            .path("registrationToken")
            .stringValue("")

        mockMvc.perform(
            post("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{"registrationToken":"$registrationToken","name":"신규 사용자","phoneNumber":"+821012345678"}""",
                ),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNED_IN"))
            .andExpect(jsonPath("$.user.name").value("신규 사용자"))
            .andExpect(jsonPath("$.user.phoneNumber").value("+821012345678"))
    }

    test("웹 콜백은 기존 사용자를 HttpOnly 갱신 쿠키와 함께 리다이렉트한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "web-subject", "web@example.com")
        userStub.seed(identity)
        oidcStub.identity = identity

        mockMvc.perform(
            get("/api/auth/oidc/kakao/callback")
                .queryParam("code", "provider-code")
                .queryParam("state", "state-from-provider"),
        )
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "https://web.example.test/auth/callback?result=SIGNED_IN"))
            .andExpect(cookie().exists("yapp_refresh_token"))
            .andExpect(cookie().httpOnly("yapp_refresh_token", true))
    }

    test("기존 사용자의 Kakao·Google·Apple 웹 콜백은 가입 쿠키를 만료하고 갱신 쿠키를 발급한다") {
        val cases = listOf(
            OidcProvider.KAKAO to "/api/auth/oidc/kakao/callback",
            OidcProvider.GOOGLE to "/api/auth/oidc/google/callback",
            OidcProvider.APPLE to "/api/auth/oidc/apple/callback",
        )
        cases.forEach { (provider, path) ->
            val identity = OidcIdentity(provider, "existing-web-${provider.name.lowercase()}", null)
            userStub.seed(identity)
            oidcStub.identity = identity
            val request = if (provider == OidcProvider.APPLE) {
                post(path).param("code", "provider-code").param("state", "state-from-provider")
            } else {
                get(path).queryParam("code", "provider-code").queryParam("state", "state-from-provider")
            }
            val response = mockMvc.perform(request.cookie(Cookie("yapp_registration_token", "stale-registration")))
                .andExpect(status().isFound)
                .andExpect(cookie().maxAge("yapp_registration_token", 0))
                .andExpect(cookie().httpOnly("yapp_registration_token", true))
                .andExpect(cookie().path("yapp_registration_token", "/"))
                .andExpect(cookie().exists("yapp_refresh_token"))
                .andExpect(cookie().httpOnly("yapp_refresh_token", true))
                .andExpect(cookie().path("yapp_refresh_token", "/"))
                .andReturn().response
            val cookies = response.getHeaders(HttpHeaders.SET_COOKIE)
            check(cookies.size == 2)
            check(cookies.all { "SameSite=LAX" in it })
        }
    }

    test("가입 토큰은 한 번 소비되면 같은 가입 요청을 거부한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "single-use-subject", null)
        oidcStub.identity = identity

        val response = mockMvc.perform(
            post("/api/auth/oidc/kakao/native-authentications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"provider-id-token","nonce":"raw-nonce"}"""),
        ).andReturn()
        val token = objectMapper.readTree(response.response.contentAsString).path("registrationToken").stringValue("")
        val body = """{"registrationToken":"$token","name":"중복 사용자","phoneNumber":"+821099999999"}"""

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk)
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_STATE_INVALID"))
    }

    test("가입 응답 유실 후 소비된 토큰 대신 새 OIDC 인증으로 기존 계정에 로그인한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "response-lost-subject", null)
        oidcStub.identity = identity
        val token = issueRegistrationToken(identity.subject)
        val body = """{"registrationToken":"$token","name":"응답 유실 사용자","phoneNumber":"+821011118001"}"""
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk)
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_STATE_INVALID"))
        mockMvc.perform(post("/api/auth/oidc/kakao/native-authentications")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"idToken":"fresh-provider-id-token","nonce":"fresh-nonce"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNED_IN"))
        mockMvc.perform(post("/api/auth/oidc/mobile-handoffs")
            .contentType(MediaType.APPLICATION_JSON).content("""{"code":"fresh-handoff"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SIGNED_IN"))
    }

    test("이름과 전화번호의 여러 입력 오류를 필드별로 반환하고 토큰 재시도를 허용한다") {
        val token = issueRegistrationToken("invalid-registration-fields")
        val invalid = """{"registrationToken":"$token","name":" ","phoneNumber":"010-1234-5678"}"""

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(invalid))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
            .andExpect(jsonPath("$.fieldErrors[0].code").value("REQUIRED"))
            .andExpect(jsonPath("$.fieldErrors[1].field").value("phoneNumber"))
            .andExpect(jsonPath("$.fieldErrors[1].code").value("INVALID_FORMAT"))

        mockMvc.perform(
            post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("""{"registrationToken":"$token","name":"수정 사용자","phoneNumber":"+821011112222"}"""),
        ).andExpect(status().isOk)
    }

    test("누락과 null 및 타입 오류를 각 요청 필드의 코드로 반환한다") {
        val token = issueRegistrationToken("missing-registration-fields")
        val cases = listOf(
            """{"registrationToken":"$token"}""" to listOf("name" to "REQUIRED", "phoneNumber" to "REQUIRED"),
            """{"registrationToken":"$token","name":null,"phoneNumber":null}""" to listOf("name" to "REQUIRED", "phoneNumber" to "REQUIRED"),
            """{"registrationToken":"$token","name":123,"phoneNumber":[]}""" to listOf("name" to "INVALID_FORMAT", "phoneNumber" to "INVALID_FORMAT"),
        )
        cases.forEach { (body, expected) ->
            val response = mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest).andReturn()
            val errors = objectMapper.readTree(response.response.contentAsString).path("fieldErrors")
            expected.forEachIndexed { index, (field, code) ->
                errors[index].path("field").stringValue() shouldBe field
                errors[index].path("code").stringValue() shouldBe code
            }
        }
    }

    test("이름 길이 초과는 name TOO_LONG으로 반환한다") {
        val token = issueRegistrationToken("long-registration-name")
        val name = "가".repeat(101)
        mockMvc.perform(
            post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("""{"registrationToken":"$token","name":"$name","phoneNumber":"+821011113333"}"""),
        ).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
            .andExpect(jsonPath("$.fieldErrors[0].code").value("TOO_LONG"))
    }

    test("전화번호 중복은 phoneNumber ALREADY_EXISTS이고 OIDC 충돌은 필드 오류가 없다") {
        val token = issueRegistrationToken("registration-conflicts")
        val body = """{"registrationToken":"$token","name":"충돌 사용자","phoneNumber":"+821011114444"}"""
        registrationCompletionStub.nextFailure = PhoneNumberAlreadyExistsException()
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("phoneNumber"))
            .andExpect(jsonPath("$.fieldErrors[0].code").value("ALREADY_EXISTS"))

        registrationCompletionStub.nextFailure = OidcIdentityAlreadyExistsException()
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"))
            .andExpect(jsonPath("$.fieldErrors").doesNotExist())

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk)
    }

    test("분류할 수 없는 가입 저장 오류는 catch-all 400이 아닌 500으로 반환한다") {
        val token = issueRegistrationToken("registration-persistence-error")
        registrationCompletionStub.nextFailure = UserRegistrationPersistenceException()
        mockMvc.perform(
            post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("""{"registrationToken":"$token","name":"저장 오류","phoneNumber":"+821011115555"}"""),
        ).andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("USER_REGISTRATION_FAILED"))
    }

    test("웹 가입은 쿠키 토큰을 사용하고 성공 시 가입 쿠키를 만료하고 갱신 쿠키를 발급한다") {
        val token = issueRegistrationToken("web-registration-cookie")
        mockMvc.perform(
            post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .cookie(Cookie("yapp_registration_token", token))
                .content("""{"name":"웹 사용자","phoneNumber":"+821011116666"}"""),
        ).andExpect(status().isOk)
            .andExpect(cookie().exists("yapp_registration_token"))
            .andExpect(cookie().maxAge("yapp_registration_token", 0))
            .andExpect(cookie().exists("yapp_refresh_token"))
            .andExpect(jsonPath("$.session.refreshToken").value(null))
    }

    test("세션 저장 실패 응답은 웹 가입 쿠키를 건드리지 않고 같은 쿠키 재시도를 허용한다") {
        val token = issueRegistrationToken("web-session-failure")
        val requestBody = """{"name":"웹 재시도 사용자","phoneNumber":"+821011118002"}"""
        registrationCompletionStub.nextFailure = UserRegistrationPersistenceException()
        val failure = mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
            .cookie(Cookie("yapp_registration_token", token)).content(requestBody))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("USER_REGISTRATION_FAILED"))
            .andReturn().response
        check(failure.getHeaders(HttpHeaders.SET_COOKIE).isEmpty())

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
            .cookie(Cookie("yapp_registration_token", token)).content(requestBody))
            .andExpect(status().isOk)
            .andExpect(cookie().maxAge("yapp_registration_token", 0))
            .andExpect(cookie().exists("yapp_refresh_token"))
    }

    test("body 가입 토큰은 웹 쿠키보다 우선하며 토큰 부재와 재사용은 기존 401로 반환한다") {
        val token = issueRegistrationToken("body-token-priority")
        val body = """{"registrationToken":"$token","name":"우선 토큰","phoneNumber":"+821011117777"}"""
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
            .content("""{"name":"토큰 없음","phoneNumber":"+821011118888"}"""))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
            .cookie(Cookie("yapp_registration_token", "invalid-cookie"))
            .content(body))
            .andExpect(status().isOk)

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_STATE_INVALID"))
    }

    test("다른 인증 요청의 오류 JSON에는 fieldErrors가 추가되지 않는다") {
        mockMvc.perform(post("/api/auth/oidc/kakao/native-authentications")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.fieldErrors").doesNotExist())
    }
    test("각 native 로그인은 현재 심사 상태 세 값과 Member 누락 null을 공통 user에 제공한다") {
        val providers = listOf("google" to OidcProvider.GOOGLE, "apple" to OidcProvider.APPLE, "kakao" to OidcProvider.KAKAO)
        providers.forEach { (endpoint, provider) ->
            listOf(backend.yappplus.user.MemberReviewStatus.PENDING, backend.yappplus.user.MemberReviewStatus.APPROVED, backend.yappplus.user.MemberReviewStatus.REJECTED, null).forEach { state ->
                val identity = OidcIdentity(provider, "review-$endpoint-$state", null)
                oidcStub.identity = identity
                userStub.seed(identity)
                approval.status = state
                val result = mockMvc.perform(post("/api/auth/oidc/$endpoint/native-authentications").contentType(MediaType.APPLICATION_JSON)
                    .content("""{"idToken":"id-token","authorizationCode":"code","nonce":"nonce"}"""))
                    .andExpect(status().isOk).andExpect(jsonPath("$.result").value("SIGNED_IN")).andReturn()
                val user = objectMapper.readTree(result.response.contentAsString).get("user")
                check(user.has("reviewStatus"))
                if (state == null) check(user.get("reviewStatus").isNull) else user.get("reviewStatus").asText() shouldBe state.name
            }
        }
        approval.status = null
    }
    test("로그인 승인 조회 실패는 400 catchall 대신 안전한 503으로 응답한다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "review-query-error", null)
        oidcStub.identity = identity
        userStub.seed(identity)
        approval.fail = true
        try {
            mockMvc.perform(post("/api/auth/oidc/google/native-authentications").contentType(MediaType.APPLICATION_JSON)
                .content("""{"idToken":"id-token","nonce":"nonce"}"""))
                .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_CHECK_UNAVAILABLE"))
        } finally { approval.fail = false }
    }

    test("Web callback의 승인 조회 실패도 안전한 503이고 성공하면 기존 302를 유지한다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "web-review-failure", null)
        oidcStub.identity = identity
        userStub.seed(identity)
        approval.fail = true
        try {
            mockMvc.perform(get("/api/auth/oidc/google/callback").param("code", "code").param("state", "state"))
                .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_CHECK_UNAVAILABLE"))
        } finally { approval.fail = false }
        mockMvc.perform(get("/api/auth/oidc/google/callback").param("code", "code").param("state", "state"))
            .andExpect(status().isFound).andExpect(header().string("Location", "https://web.example.test/auth/callback?result=SIGNED_IN"))
    }

    test("mobile handoff의 공통 user 응답에도 승인 상태가 포함된다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "handoff-review-response", null)
        oidcStub.identity = identity
        userStub.seed(identity)
        approval.status = backend.yappplus.user.MemberReviewStatus.APPROVED
        try {
            mockMvc.perform(post("/api/auth/oidc/mobile-handoffs").contentType(MediaType.APPLICATION_JSON).content("""{"code":"handoff-review"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.user.reviewStatus").value("APPROVED"))
        } finally { approval.status = null }
    }

})

@TestConfiguration(proxyBeanMethods = false)
internal class StubAuthTestConfiguration {
    @Bean
    fun authenticationDecisionStub(
        userPort: UserPort,
        registrationTokenPort: RegistrationTokenPort,
        sessionPort: SessionPort,
        approval: StubApprovalQueryPort,
    ): AuthenticationDecisionPort = object : AuthenticationDecisionPort {
        override fun authenticate(identity: OidcIdentity, now: Instant, registrationTokenTtlSeconds: Long): AuthenticationResult {
            val existing = userPort.find(identity.provider, identity.subject)
            return if (existing == null) AuthenticationResult.SignupRequired(
                registrationTokenPort.issue(identity, now.plusSeconds(registrationTokenTtlSeconds)),
            ) else {
                val reviewStatus = approval.findReviewStatus(backend.yappplus.user.UserId(existing.id))
                AuthenticationResult.SignedIn(existing, sessionPort.issue(existing.id, now), reviewStatus)
            }
        }
    }

    @Bean fun approvalQueryStub() = StubApprovalQueryPort()

    @Bean
    @Primary
    fun oidcStub(): StubOidcPort = StubOidcPort()

    @Bean
    @Primary
    fun userStub(): StubUserPort = StubUserPort()

    @Bean
    @Primary
    fun registrationTokenStub(): RegistrationTokenPort = StubRegistrationTokenPort()

    @Bean
    @Primary
    fun registrationCompletionStub(
        registrationTokenPort: RegistrationTokenPort,
        userPort: UserPort,
        sessionPort: SessionPort,
    ): StubRegistrationCompletionPort = StubRegistrationCompletionPort(registrationTokenPort, userPort, sessionPort)

    @Bean
    @Primary
    fun sessionStub(): SessionPort = StubSessionPort()

    @Bean
    @Primary
    fun memberApprovalStub(): MemberApprovalPort = object : MemberApprovalPort {
        override fun findPending(pageSize: Int, status: backend.yappplus.user.MemberReviewStatus?, cursor: backend.yappplus.member.application.MemberListCursor?): PendingMemberPage = PendingMemberPage(emptyList(), null)
        override fun findCursorAnchor(memberId: Long): backend.yappplus.member.application.MemberListCursor? = null
        override fun findDetail(memberId: MemberId): MemberDetailView = error("not used")
        override fun findRosterCandidates(memberId: MemberId, generationId: Long): List<RosterCandidateView> = emptyList()
        override fun approve(command: backend.yappplus.member.application.ApproveMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView = error("not used")
        override fun reject(command: backend.yappplus.member.application.RejectMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView = error("not used")
    }
}

internal class StubOidcPort : OidcPort {
    var identity = OidcIdentity(OidcProvider.KAKAO, "default-subject", null)
    var nextFailure: RuntimeException? = null

    override fun verifyNative(credential: NativeOidcCredential): OidcIdentity {
        nextFailure?.let { failure ->
            nextFailure = null
            throw failure
        }
        return identity
    }

    override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization =
        BrowserAuthorization(URI.create("https://provider.example.test/authorize"), "stub-state")

    override fun completeBrowser(callback: BrowserCallback): BrowserAuthentication =
        BrowserAuthentication(identity, ClientType.WEB)

    override fun consumeMobileHandoff(code: String): OidcIdentity = identity
}

internal class StubUserPort : UserPort {
    private val sequence = AtomicLong(0)
    private val users = ConcurrentHashMap<Pair<OidcProvider, String>, UserRecord>()

    fun seed(identity: OidcIdentity) {
        val user = UserRecord(
            id = sequence.incrementAndGet(),
            name = "기존 사용자",
            phoneNumber = "+821011111111",
            provider = identity.provider,
            subject = identity.subject,
            email = identity.email,
        )
        users[identity.provider to identity.subject] = user
    }

    override fun find(provider: OidcProvider, subject: String): UserRecord? = users[provider to subject]

    override fun create(name: String, phoneNumber: String, identity: OidcIdentity): UserRecord {
        val user = UserRecord(
            id = sequence.incrementAndGet(),
            name = name,
            phoneNumber = phoneNumber,
            provider = identity.provider,
            subject = identity.subject,
            email = identity.email,
        )
        users[identity.provider to identity.subject] = user
        return user
    }
}

internal class StubRegistrationTokenPort : RegistrationTokenPort {
    private val grants = ConcurrentHashMap<String, OidcIdentity>()
    private val generator = StubTokenGenerator("registration")

    override fun issue(identity: OidcIdentity, expiresAt: Instant): RegistrationGrant {
        val token = generator.generate()
        grants[token] = identity
        return RegistrationGrant(token, identity, expiresAt)
    }

    override fun consume(token: String, now: Instant): OidcIdentity =
        grants.remove(token) ?: throw backend.yappplus.auth.application.RegistrationTokenInvalidException()
}

internal class StubRegistrationCompletionPort(
    private val registrations: RegistrationTokenPort,
    private val users: UserPort,
    private val sessions: SessionPort,
) : RegistrationCompletionPort {
    var nextFailure: RuntimeException? = null

    override fun complete(token: String, name: String, phoneNumber: String, now: Instant): RegistrationCompletion {
        nextFailure?.let { failure ->
            nextFailure = null
            throw failure
        }
        val user = users.create(name, phoneNumber, registrations.consume(token, now))
        return RegistrationCompletion(user, sessions.issue(user.id, now))
    }
}

internal class StubSessionPort : SessionPort {
    private val generator = StubTokenGenerator("session")
    private val refreshTokens = ConcurrentHashMap<String, Long>()

    override fun issue(userId: Long, now: Instant): SessionTokens {
        val tokens = tokens(userId, now)
        refreshTokens[tokens.refreshToken] = userId
        return tokens
    }

    override fun renew(refreshToken: String, now: Instant): SessionTokens {
        val userId = refreshTokens.remove(refreshToken)
            ?: throw backend.yappplus.auth.application.SessionInvalidException()
        return issue(userId, now)
    }

    override fun revoke(refreshToken: String, now: Instant) {
        refreshTokens.remove(refreshToken)
    }

    private fun tokens(userId: Long, now: Instant) = SessionTokens(
        accessToken = if (userId == 1L) "access-token-1" else generator.generate(),
        refreshToken = generator.generate(),
        accessExpiresAt = now.plusSeconds(3600),
        refreshExpiresAt = now.plusSeconds(2592000),
    )
}

internal class StubTokenGenerator(private val prefix: String) : RandomTokenGenerator {
    private val sequence = AtomicLong(0)

    override fun generate(): String = "$prefix-token-${sequence.incrementAndGet()}"
}

internal class StubApprovalQueryPort : backend.yappplus.user.application.MemberApprovalQueryPort {
    var status: backend.yappplus.user.MemberReviewStatus? = null
    var fail = false
    override fun findReviewStatus(userId: backend.yappplus.user.UserId): backend.yappplus.user.MemberReviewStatus? {
        if (fail) throw backend.yappplus.user.application.MemberApprovalCheckUnavailableException()
        return status
    }
}
