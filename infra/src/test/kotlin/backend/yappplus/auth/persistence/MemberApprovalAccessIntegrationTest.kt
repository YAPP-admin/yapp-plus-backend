package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalQueryPort
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [AuthPersistenceAdapterIntegrationTest.TestApplication::class], properties = ["spring.config.import=classpath:application-db.yml"])
@ApplyExtension(SpringExtension::class)
internal class MemberApprovalAccessIntegrationTest @Autowired constructor(
    private val port: MemberApprovalQueryPort,
    private val users: UserPort,
    private val decision: AuthenticationDecisionPort,
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
    private val authUsers: AuthUserJpaRepository,
    private val identityLock: OidcIdentityLock,
    private val registrations: backend.yappplus.auth.application.RegistrationTokenPort,
    private val sessions: backend.yappplus.auth.application.SessionPort,
    private val state: OidcStateStore,
) : BehaviorSpec({
    given("현재 DB Member 상태와 로그인 결과") {
        then("대기·승인·반려·누락을 원래 상태로 반환하며 삭제된 사용자는 null이다") {
            TransactionTemplate(transactionManager).executeWithoutResult { tx ->
                try {
                    val id = UUID.randomUUID().toString()
                    val identity = OidcIdentity(OidcProvider.GOOGLE, "approval-read-$id", null)
                    val user = users.create("승인 확인", "+8210" + id.filter(Char::isDigit).take(8).padEnd(8,'0'), identity)
                    val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('password',gen_salt('bf',12))) RETURNING id", Long::class.java, "approval-read-$id")!!
                    fun actual(expected: MemberReviewStatus?) {
                        port.findReviewStatus(UserId(user.id)) shouldBe expected
                        (decision.authenticate(identity, Instant.now(), 600) as AuthenticationResult.SignedIn).reviewStatus shouldBe expected
                    }
                    actual(MemberReviewStatus.PENDING)
                    jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=now() WHERE user_id=?", user.id)
                    actual(MemberReviewStatus.APPROVED)
                    jdbc.update("UPDATE members SET review_status='REJECTED',review_source='STAFF',reviewed_by_staff_id=?,rejection_reason='테스트 반려' WHERE user_id=?", staff, user.id)
                    actual(MemberReviewStatus.REJECTED)
                    jdbc.update("DELETE FROM members WHERE user_id=?", user.id)
                    actual(null)
                    jdbc.update("UPDATE users SET deleted_at=now() WHERE id=?", user.id)
                    port.findReviewStatus(UserId(user.id)) shouldBe null
                } finally { tx.setRollbackOnly() }
            }
        }
        then("저장소 SQL 실패를 application 오류로 변환한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { tx ->
                try {
                    jdbc.execute("ALTER TABLE members RENAME TO approval_test_hidden_members")
                    shouldThrow<MemberApprovalCheckUnavailableException> { port.findReviewStatus(UserId(1)) }
                } finally { tx.setRollbackOnly() }
            }
        }
        then("실제 로그인 조회 실패 시 세션은 없고 handoff 소비도 롤백되어 재시도할 수 있다") {
            val unique = UUID.randomUUID().toString()
            val now = Instant.now()
            val identity = OidcIdentity(OidcProvider.GOOGLE, "approval-transaction-$unique", null)
            val user = users.create("조회 실패 경계", "+8210" + unique.filter(Char::isDigit).take(8).padEnd(8,'1'), identity)
            val code = "approval-$unique"
            val failing = JpaAuthenticationDecisionAdapter(jdbc, identityLock, authUsers, registrations, sessions,
                MemberApprovalQueryPort { throw MemberApprovalCheckUnavailableException() }, transactionManager)
            val oidc = object : backend.yappplus.auth.application.OidcPort {
                override fun consumeMobileHandoff(code: String) = state.consumeMobileHandoff(code, now)
                override fun verifyNative(credential: backend.yappplus.auth.application.NativeOidcCredential): OidcIdentity = error("사용하지 않음")
                override fun startBrowser(provider: OidcProvider, clientType: backend.yappplus.auth.application.ClientType): backend.yappplus.auth.application.BrowserAuthorization = error("사용하지 않음")
                override fun completeBrowser(callback: backend.yappplus.auth.application.BrowserCallback): backend.yappplus.auth.application.BrowserAuthentication = error("사용하지 않음")
            }
            try {
                shouldThrow<MemberApprovalCheckUnavailableException> { failing.authenticate(identity, now, 600) }
                jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE user_id=?", Int::class.java, user.id) shouldBe 0
                state.createMobileHandoff(code, identity, now.plusSeconds(600))
                val handoff = JpaHandoffAuthenticationAdapter(oidc, failing, transactionManager)
                shouldThrow<MemberApprovalCheckUnavailableException> { handoff.authenticate(code, now, 600) }
                jdbc.queryForObject("SELECT count(*) FROM oidc_mobile_handoffs WHERE code_hash=? AND consumed_at IS NULL", Int::class.java, code) shouldBe 1
                jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE user_id=?", Int::class.java, user.id) shouldBe 0
                val recovered = JpaHandoffAuthenticationAdapter(oidc, decision, transactionManager).authenticate(code, now, 600) as AuthenticationResult.SignedIn
                recovered.reviewStatus shouldBe MemberReviewStatus.PENDING
                jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE user_id=?", Int::class.java, user.id) shouldBe 1
            } finally {
                jdbc.update("DELETE FROM oidc_mobile_handoffs WHERE code_hash=?", code)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user.id)
                jdbc.update("DELETE FROM members WHERE user_id=?", user.id)
                jdbc.update("DELETE FROM users WHERE id=?", user.id)
            }
        }

    }
})
