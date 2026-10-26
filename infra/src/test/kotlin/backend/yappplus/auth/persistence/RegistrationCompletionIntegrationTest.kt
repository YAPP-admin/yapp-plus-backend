package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.OidcIdentityAlreadyExistsException
import backend.yappplus.auth.application.AuthService
import backend.yappplus.auth.application.BrowserAuthentication
import backend.yappplus.auth.application.BrowserAuthorization
import backend.yappplus.auth.application.BrowserCallback
import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.auth.application.PhoneNumberAlreadyExistsException
import backend.yappplus.auth.application.RegisterUserCommand
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionTokens
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(
    classes = [AuthPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "yappplus.auth.token.access-ttl-seconds=3600",
        "yappplus.auth.token.refresh-ttl-seconds=2592000",
    ],
)
@ApplyExtension(SpringExtension::class)
internal class RegistrationCompletionIntegrationTest @Autowired constructor(
    private val completion: RegistrationCompletionPort,
    private val registrations: RegistrationTokenPort,
    private val users: UserPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-14T00:00:00Z")

    fun cleanRegistrationRows() {
        val matchingUsers = "SELECT id FROM users WHERE oidc_subject LIKE 'field-error-%'"
        jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id IN ($matchingUsers))")
        jdbc.update("DELETE FROM members WHERE user_id IN ($matchingUsers)")
        jdbc.update("DELETE FROM users WHERE oidc_subject LIKE 'field-error-%'")
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'field-error-%'")
    }

    beforeSpec { cleanRegistrationRows() }
    afterSpec { cleanRegistrationRows() }

    given("이미 사용 중인 전화번호와 별도 OIDC 식별자") {
        val existingIdentity = OidcIdentity(OidcProvider.KAKAO, "field-error-phone-existing", null)
        val existingToken = registrations.issue(existingIdentity, now.plusSeconds(600)).token
        completion.complete(existingToken, "기존 사용자", "+821011110001", now)
        val newIdentity = OidcIdentity(OidcProvider.KAKAO, "field-error-phone-new", null)
        val newToken = registrations.issue(newIdentity, now.plusSeconds(600)).token

        `when`("같은 전화번호로 가입을 시도하면") {
            then("전화번호 충돌로 분류하고 토큰을 복원해 다른 번호로 재시도할 수 있다") {
                shouldThrow<PhoneNumberAlreadyExistsException> {
                    completion.complete(newToken, "새 사용자", "+821011110001", now)
                }
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                    Int::class.java,
                    sha256(newToken),
                ) shouldBe 1

                completion.complete(newToken, "새 사용자", "+821011110002", now).phoneNumber shouldBe "+821011110002"
                shouldThrow<RegistrationTokenInvalidException> {
                    completion.complete(newToken, "새 사용자", "+821011110003", now)
                }
            }
        }
    }

    given("이미 가입한 OIDC 식별자") {
        val identity = OidcIdentity(OidcProvider.APPLE, "field-error-identity", null)
        completion.complete(registrations.issue(identity, now.plusSeconds(600)).token, "기존 사용자", "+821011110004", now)
        val duplicateToken = registrations.issue(identity, now.plusSeconds(600)).token

        then("OIDC identity 충돌로 분류하고 실패한 토큰을 소비하지 않는다") {
            shouldThrow<OidcIdentityAlreadyExistsException> {
                completion.complete(duplicateToken, "다른 이름", "+821011110005", now)
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                Int::class.java,
                sha256(duplicateToken),
            ) shouldBe 1
        }
    }

    given("하나의 가입 토큰을 동시에 제출하는 두 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-concurrent", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token

        then("한 요청만 User와 Member를 생성하고 다른 요청은 소비된 토큰으로 거부한다") {
            val executor = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val results = listOf("+821011110006", "+821011110007").map { phone ->
                    executor.submit<Result<Long>> {
                        start.await()
                        runCatching { completion.complete(token, "동시 사용자", phone, now).id }
                    }
                }
                start.countDown()
                val completed = results.map { it.get(10, TimeUnit.SECONDS) }
                completed.count { it.isSuccess } shouldBe 1
                completed.count { it.exceptionOrNull() is RegistrationTokenInvalidException } shouldBe 1
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                    Int::class.java,
                    identity.subject,
                ) shouldBe 1
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM members WHERE user_id IN (SELECT id FROM users WHERE oidc_subject = ?)",
                    Int::class.java,
                    identity.subject,
                ) shouldBe 1
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("User 저장이 끝난 후 세션 발급이 실패하는 가입 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-session-failure", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token
        val service = AuthService(
            oidcPort = object : OidcPort {
                override fun verifyNative(credential: NativeOidcCredential): OidcIdentity = error("사용하지 않는 경로")
                override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization = error("사용하지 않는 경로")
                override fun completeBrowser(callback: BrowserCallback): BrowserAuthentication = error("사용하지 않는 경로")
                override fun consumeMobileHandoff(code: String): OidcIdentity = error("사용하지 않는 경로")
            },
            userPort = users,
            registrationTokenPort = registrations,
            registrationCompletionPort = completion,
            sessionPort = object : SessionPort {
                override fun issue(userId: Long, now: Instant): SessionTokens = error("세션 발급 실패")
                override fun renew(refreshToken: String, now: Instant): SessionTokens = error("사용하지 않는 경로")
                override fun revoke(refreshToken: String, now: Instant) = error("사용하지 않는 경로")
            },
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        then("User와 소비된 토큰이 커밋된 상태로 남는다") {
            shouldThrow<IllegalStateException> {
                service.register(RegisterUserCommand(token, "세션 실패 사용자", "+821011110008"))
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                Int::class.java,
                identity.subject,
            ) shouldBe 1
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NOT NULL",
                Int::class.java,
                sha256(token),
            ) shouldBe 1
        }
    }
})
