package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.OidcIdentityAlreadyExistsException
import backend.yappplus.auth.application.PhoneNumberAlreadyExistsException
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionTokens
import backend.yappplus.auth.application.UserRegistrationPersistenceException
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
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
    private val sessions: SessionPort,
    private val tokenRepository: RegistrationTokenJpaRepository,
    private val identityLock: OidcIdentityLock,
    private val transactionManager: PlatformTransactionManager,
    private val autoApproval: RegistrationAutoApproval,
    private val entityManager: EntityManager,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-14T00:00:00Z")

    fun cleanRegistrationRows() {
        val matchingUsers = "SELECT id FROM users WHERE oidc_subject LIKE 'field-error-%'"
        jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id IN ($matchingUsers))")
        jdbc.update("DELETE FROM auth_sessions WHERE user_id IN ($matchingUsers)")
        jdbc.update("DELETE FROM members WHERE user_id IN ($matchingUsers)")
        jdbc.update("DELETE FROM users WHERE oidc_subject LIKE 'field-error-%'")
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'field-error-%'")
        jdbc.update("DELETE FROM apple_identity_states WHERE oidc_subject LIKE 'field-error-%'")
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

                completion.complete(newToken, "새 사용자", "+821011110002", now).user.phoneNumber shouldBe "+821011110002"
                shouldThrow<RegistrationTokenInvalidException> {
                    completion.complete(newToken, "새 사용자", "+821011110003", now)
                }
            }
        }
    }

    given("이미 가입한 OIDC 식별자") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-identity", null)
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

    given("V38 적용 전 발급된 Apple 가입 토큰에 검증된 발급 시각이 없으면") {
        val subject = "field-error-legacy-apple"
        val token = registrations.issue(OidcIdentity(OidcProvider.APPLE, subject, null), now.plusSeconds(600)).token
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status) VALUES (?, ?, 'PERMANENTLY_BLOCKED')",
            "legacy-primary-app", subject,
        )

        then("영구 차단 상태를 우회해 신규 User와 세션을 생성하지 않는다") {
            shouldThrow<RegistrationTokenInvalidException> {
                completion.complete(token, "차단 사용자", "+821011110099", now)
            }
            jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE oidc_subject = ?", Long::class.java, subject) shouldBe 0L
            jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE user_id IN (SELECT id FROM users WHERE oidc_subject = ?)", Long::class.java, subject) shouldBe 0L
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
                        runCatching { completion.complete(token, "동시 사용자", phone, now).user.id }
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
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM auth_sessions WHERE user_id IN (SELECT id FROM users WHERE oidc_subject = ?)",
                    Int::class.java,
                    identity.subject,
                ) shouldBe 1
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("세션 저장 직후 예외가 발생하는 가입 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-session-failure", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token
        var issuedUserId: Long? = null
        val failingSessions = object : SessionPort by sessions {
            override fun issue(userId: Long, now: Instant): SessionTokens {
                sessions.issue(userId, now)
                entityManager.flush()
                issuedUserId = userId
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM auth_sessions WHERE user_id = ?",
                    Int::class.java,
                    userId,
                ) shouldBe 1
                error("세션 저장 직후 실패")
            }
        }
        val failingCompletion = JpaRegistrationCompletionPort(jdbc, registrations, users, failingSessions, tokenRepository, identityLock, transactionManager, autoApproval)

        then("가입 관련 행과 세션을 모두 롤백하고 같은 토큰으로 재시도한다") {
            shouldThrow<UserRegistrationPersistenceException> {
                failingCompletion.complete(token, "세션 실패 사용자", "+821011110008", now)
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                Int::class.java,
                identity.subject,
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM members WHERE user_id IN (SELECT id FROM users WHERE oidc_subject = ?)",
                Int::class.java,
                identity.subject,
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_sessions WHERE user_id = ?",
                Int::class.java,
                requireNotNull(issuedUserId),
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                Int::class.java,
                sha256(token),
            ) shouldBe 1
            completion.complete(token, "세션 실패 사용자", "+821011110008", now).user.id shouldBe
                users.find(identity.provider, identity.subject)?.id
        }
    }

    given("가입 완료 포트의 커밋 단계가 실패하는 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-commit-failure", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token
        val failingCommitManager = object : PlatformTransactionManager by transactionManager {
            override fun commit(status: TransactionStatus) {
                transactionManager.rollback(status)
                throw TransactionSystemException("커밋 단계 실패 주입")
            }
        }
        val failingCompletion = JpaRegistrationCompletionPort(jdbc, registrations, users, sessions, tokenRepository, identityLock, failingCommitManager, autoApproval)

        then("커밋 단계 예외를 가입 실패로 변환하고 토큰과 저장 행을 롤백한다") {
            shouldThrow<UserRegistrationPersistenceException> {
                failingCompletion.complete(token, "커밋 실패 사용자", "+821011110009", now)
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                Int::class.java,
                identity.subject,
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                Int::class.java,
                sha256(token),
            ) shouldBe 1
        }
    }

    given("참여한 세션 저장 단계가 트랜잭션을 rollback-only로 표시하는 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-rollback-only", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token
        val rollbackSessions = object : SessionPort by sessions {
            override fun issue(userId: Long, now: Instant): SessionTokens =
                requireNotNull(TransactionTemplate(transactionManager).execute { status ->
                    val issued = sessions.issue(userId, now)
                    status.setRollbackOnly()
                    issued
                })
        }
        val rollbackCompletion = JpaRegistrationCompletionPort(jdbc, registrations, users, rollbackSessions, tokenRepository, identityLock, transactionManager, autoApproval)

        then("성공을 반환하지 않고 가입 실패로 변환해 모든 변경을 롤백한다") {
            shouldThrow<UserRegistrationPersistenceException> {
                rollbackCompletion.complete(token, "롤백 사용자", "+821011110011", now)
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                Int::class.java,
                identity.subject,
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                Int::class.java,
                sha256(token),
            ) shouldBe 1
        }
    }

    given("상위 트랜잭션이 이미 열린 가입 요청") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "field-error-ambient-transaction", null)
        val token = registrations.issue(identity, now.plusSeconds(600)).token

        then("가입 완료 포트가 쓰기 전에 거부하고 토큰을 보존한다") {
            TransactionTemplate(transactionManager).execute {
                shouldThrow<UserRegistrationPersistenceException> {
                    completion.complete(token, "상위 트랜잭션 사용자", "+821011110010", now)
                }
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                Int::class.java,
                identity.subject,
            ) shouldBe 0
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM registration_tokens WHERE token_hash = ? AND consumed_at IS NULL",
                Int::class.java,
                sha256(token),
            ) shouldBe 1
        }
    }
})
