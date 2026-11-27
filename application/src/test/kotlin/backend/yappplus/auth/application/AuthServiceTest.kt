package backend.yappplus.auth.application

import backend.yappplus.user.OidcProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AuthServiceTest : FunSpec({
    val now = Instant.parse("2026-01-01T00:00:00Z")
    val clock = Clock.fixed(now, ZoneOffset.UTC)

    test("기존 OIDC 사용자는 로그인 결과와 세션을 반환한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "subject-1", "user@example.com")
        val user = UserRecord(1L, "홍길동", "+821012345678", OidcProvider.KAKAO, "subject-1", "user@example.com")
        val session = SessionTokens("access", "refresh", now.plusSeconds(3600), now.plusSeconds(7200))
        val service = service(
            oidc = FakeOidc(identity),
            users = FakeUsers(user),
            sessions = FakeSessions(session),
        )

        val result = service.authenticateNative(
            AuthenticateNativeCommand(NativeOidcCredential(OidcProvider.KAKAO, "id-token", null, "nonce")),
        )

        result shouldBe AuthenticationResult.SignedIn(user, session)
    }

    test("신규 OIDC 사용자는 가입 토큰만 발급한다") {
        val identity = OidcIdentity(OidcProvider.APPLE, "subject-2", null)
        val grant = RegistrationGrant("registration", identity, now.plusSeconds(600))
        val registrations = FakeRegistrations(grant)
        val service = service(
            oidc = FakeOidc(identity),
            users = FakeUsers(null),
            registrations = registrations,
        )

        val result = service.authenticateNative(
            AuthenticateNativeCommand(NativeOidcCredential(OidcProvider.APPLE, "id-token", "code", "nonce")),
        )

        result shouldBe AuthenticationResult.SignupRequired(grant)
        registrations.issuedIdentity shouldBe identity
    }

    test("가입 토큰으로 사용자를 생성하고 세션을 발급한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "subject-3", null)
        val user = UserRecord(3L, "김철수", "+821099999999", OidcProvider.KAKAO, "subject-3", null)
        val session = SessionTokens("access", "refresh", now.plusSeconds(3600), now.plusSeconds(7200))
        val registrations = FakeRegistrations(RegistrationGrant("registration", identity, now.plusSeconds(600)))
        val users = FakeUsers(user)
        val sessions = FakeSessions(session)
        val service = service(users = users, registrations = registrations, sessions = sessions)

        val result = service.register(RegisterUserCommand("registration", "김철수", "+821099999999"))

        result shouldBe AuthenticationResult.SignedIn(user, session)
        users.createdName shouldBe "김철수"
        users.createdPhone shouldBe "+821099999999"
        sessions.issuedUserId shouldBe 3L
    }

    test("잘못된 전화번호로는 사용자를 생성하지 않는다") {
        val users = FakeUsers(null)
        val service = service(users = users)

        shouldThrow<InvalidRegistrationFieldException> {
            service.register(RegisterUserCommand("registration", "홍길동", "010-1234-5678"))
        }
        users.createdName shouldBe null
    }

    test("잘못된 이름은 가입 토큰을 소비하지 않는다") {
        val registrations = FakeRegistrations()
        val service = service(registrations = registrations)

        val error = shouldThrow<InvalidRegistrationFieldException> {
            service.register(RegisterUserCommand("registration", " ", "+821012345678"))
        }

        error.field shouldBe "name"
        error.reason shouldBe "REQUIRED"
        registrations.consumedCount shouldBe 0
    }

    test("모바일 handoff 인증은 소비와 로그인 판정을 묶은 포트에 위임한다") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "handoff-subject", null)
        val grant = RegistrationGrant("new-registration", identity, now.plusSeconds(600))
        var receivedCode: String? = null
        val service = AuthService(
            FakeOidc(identity), FakeUsers(null), FakeRegistrations(),
            RegistrationCompletionPort { _, _, _, _ -> error("사용하지 않음") },
            FakeSessions(), clock, backend.yappplus.user.application.MemberApprovalQueryPort { null },
            handoffAuthenticationPort = HandoffAuthenticationPort { code, at, ttl ->
                receivedCode = code
                at shouldBe now
                ttl shouldBe 600
                AuthenticationResult.SignupRequired(grant)
            },
        )

        service.authenticateHandoff(AuthenticateHandoffCommand("handoff-code")) shouldBe AuthenticationResult.SignupRequired(grant)
        receivedCode shouldBe "handoff-code"
    }
    test("서비스 fallback 로그인도 현재 승인 상태를 세션 발급 전에 읽는다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "review-fallback", null)
        val user = UserRecord(10, "회원", "+821012345678", identity.provider, identity.subject, null)
        val sessions = FakeSessions()
        val service = AuthService(FakeOidc(identity), FakeUsers(user), FakeRegistrations(),
            RegistrationCompletionPort { _, _, _, _ -> error("사용 안 함") }, sessions, clock,
            backend.yappplus.user.application.MemberApprovalQueryPort { backend.yappplus.user.MemberReviewStatus.REJECTED })
        (service.authenticateNative(AuthenticateNativeCommand(NativeOidcCredential(identity.provider,"token",null,"nonce"))) as AuthenticationResult.SignedIn)
            .reviewStatus shouldBe backend.yappplus.user.MemberReviewStatus.REJECTED
        sessions.issuedUserId shouldBe user.id
    }
    test("승인 상태 조회 실패는 fallback 세션을 발급하지 않는다") {
        val identity = OidcIdentity(OidcProvider.GOOGLE, "review-failed", null)
        val user = UserRecord(11, "회원", "+821012345679", identity.provider, identity.subject, null)
        val sessions = FakeSessions()
        val service = AuthService(FakeOidc(identity), FakeUsers(user), FakeRegistrations(),
            RegistrationCompletionPort { _, _, _, _ -> error("사용 안 함") }, sessions, clock,
            backend.yappplus.user.application.MemberApprovalQueryPort { throw backend.yappplus.user.application.MemberApprovalCheckUnavailableException() })
        shouldThrow<backend.yappplus.user.application.MemberApprovalCheckUnavailableException> {
            service.authenticateNative(AuthenticateNativeCommand(NativeOidcCredential(identity.provider,"token",null,"nonce")))
        }
        sessions.issuedUserId shouldBe null
    }

}) {
    companion object {
        private fun service(
            oidc: OidcPort = FakeOidc(OidcIdentity(OidcProvider.KAKAO, "subject", null)),
            users: FakeUsers = FakeUsers(null),
            registrations: FakeRegistrations = FakeRegistrations(),
            sessions: FakeSessions = FakeSessions(),
        ) = AuthService(
            oidc,
            users,
            registrations,
            RegistrationCompletionPort { token, name, phoneNumber, now ->
                val user = users.create(name, phoneNumber, registrations.consume(token, now))
                RegistrationCompletion(user, sessions.issue(user.id, now))
            },
            sessions,
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
            backend.yappplus.user.application.MemberApprovalQueryPort { null },
        )
    }
}

private class FakeOidc(private val identity: OidcIdentity) : OidcPort {
    override fun verifyNative(credential: NativeOidcCredential): OidcIdentity = identity
    override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization =
        BrowserAuthorization(java.net.URI.create("https://provider.test"), "state")
    override fun completeBrowser(callback: BrowserCallback): BrowserAuthentication = BrowserAuthentication(identity, ClientType.WEB)
    override fun consumeMobileHandoff(code: String): OidcIdentity = identity
}

private class FakeUsers(private val found: UserRecord?) : UserPort {
    var createdName: String? = null
    var createdPhone: String? = null
    override fun find(provider: OidcProvider, subject: String): UserRecord? = found
    override fun create(name: String, phoneNumber: String, identity: OidcIdentity): UserRecord {
        createdName = name
        createdPhone = phoneNumber
        return found ?: UserRecord(1L, name, phoneNumber, identity.provider, identity.subject, identity.email)
    }
}

private class FakeRegistrations(private val grant: RegistrationGrant? = null) : RegistrationTokenPort {
    var issuedIdentity: OidcIdentity? = null
    var consumedCount: Int = 0
    override fun issue(identity: OidcIdentity, expiresAt: Instant): RegistrationGrant {
        issuedIdentity = identity
        return grant ?: RegistrationGrant("registration", identity, expiresAt)
    }
    override fun consume(token: String, now: Instant): OidcIdentity {
        consumedCount++
        return grant?.identity ?: OidcIdentity(OidcProvider.KAKAO, "subject", null)
    }
}

private class FakeSessions(
    private val tokenSet: SessionTokens = SessionTokens("access", "refresh", Instant.MAX, Instant.MAX),
) : SessionPort {
    var issuedUserId: Long? = null
    override fun issue(userId: Long, now: Instant): SessionTokens {
        issuedUserId = userId
        return tokenSet
    }
    override fun renew(refreshToken: String, now: Instant): SessionTokens = tokenSet
    override fun revoke(refreshToken: String, now: Instant) = Unit
}
