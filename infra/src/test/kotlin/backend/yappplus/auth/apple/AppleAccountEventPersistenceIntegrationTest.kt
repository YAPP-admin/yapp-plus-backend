package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@SpringBootTest(
    classes = [AppleAccountEventPersistenceIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class AppleAccountEventPersistenceIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val transactions: PlatformTransactionManager,
) : BehaviorSpec({
    val now = Instant.now().plusSeconds(60)
    val adapter = AppleAccountEventPersistence(jdbc, OidcIdentityLock(jdbc), transactions, Clock.fixed(now, ZoneOffset.UTC))
    val transaction = TransactionTemplate(transactions)

    given("Apple 계정의 동의 철회 알림") {
        val subject = "event-subject-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val sessionId = UUID.randomUUID()
        createSession(jdbc, userId, sessionId, now)
        val event = appleEvent(subject, now, "event-${UUID.randomUUID()}", AppleAccountEventType.CONSENT_REVOKED)

        `when`("서명 검증이 끝난 이벤트를 적용하면") {
            adapter.process(event) shouldBe AppleEventOutcome.APPLIED

            then("세션만 폐기하고 회원 정보와 기수 소속은 유지한다") {
                jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE session_id=?", Boolean::class.java, sessionId) shouldBe true
                jdbc.queryForObject("SELECT name FROM users WHERE id=?", String::class.java, userId) shouldBe "Apple 이벤트 사용자"
                jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "REVOKED"
            }

            then("동일 jti 재전송에는 효과를 다시 적용하지 않는다") {
                adapter.process(event) shouldBe AppleEventOutcome.DUPLICATE
            }

            then("더 늦은 Apple 인증은 같은 User의 상태를 복구한다") {
                adapter.recordAuthentication(event.primaryAppId, subject, userId, now.plusSeconds(1))
                jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "ACTIVE"
                adapter.process(event.copy(notificationId = "stale-${UUID.randomUUID()}")) shouldBe AppleEventOutcome.STALE
            }
        }
    }

    given("Apple 계정 영구 삭제 알림") {
        val subject = "deleted-subject-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val event = appleEvent(subject, now, "deleted-${UUID.randomUUID()}", AppleAccountEventType.ACCOUNT_DELETED)

        `when`("계정 삭제 이벤트를 적용하면") {
            adapter.process(event) shouldBe AppleEventOutcome.APPLIED

            then("같은 Apple 신원 재인증을 거부하고 YAPP 사용자는 비식별화하지 않는다") {
                shouldThrow<AppleIdentityBlockedException> {
                    adapter.recordAuthentication(event.primaryAppId, subject, userId, now.plusSeconds(2))
                }
                jdbc.queryForObject("SELECT name FROM users WHERE id=?", String::class.java, userId) shouldBe "Apple 이벤트 사용자"
                jdbc.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id=?", Boolean::class.java, userId) shouldBe true
            }
        }
    }

    given("새 인증보다 이른 시각의 Apple 계정 영구 삭제 알림") {
        val subject = "late-deletion-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val authenticatedAt = now.plusSeconds(10)
        transaction.executeWithoutResult {
            adapter.recordAuthentication("org.yapp.yappplus", subject, userId, authenticatedAt)
        }
        val deletion = appleEvent(subject, now, "late-deletion-${UUID.randomUUID()}", AppleAccountEventType.ACCOUNT_DELETED)

        `when`("서명이 검증된 삭제 알림이 뒤늦게 도착하면") {
            adapter.process(deletion) shouldBe AppleEventOutcome.APPLIED

            then("최근 인증 시각과 관계없이 같은 Apple 신원을 영구 차단한다") {
                jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe
                    "PERMANENTLY_BLOCKED"
                shouldThrow<AppleIdentityBlockedException> {
                    adapter.recordAuthentication("org.yapp.yappplus", subject, userId, now.plusSeconds(20))
                }
            }
        }
    }

    given("Apple 인증 직후 같은 초에 동의 철회가 일어나면") {
        val subject = "same-second-auth-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val sessionId = UUID.randomUUID()
        createSession(jdbc, userId, sessionId, now)
        val second = now.truncatedTo(ChronoUnit.SECONDS)
        transaction.executeWithoutResult { adapter.recordAuthentication("org.yapp.yappplus", subject, userId, second) }

        then("동률 이벤트를 과거로 오인하지 않고 세션을 폐기한다") {
            adapter.process(appleEvent(subject, now, "same-auth-${UUID.randomUUID()}", AppleAccountEventType.CONSENT_REVOKED)
                .copy(occurredAt = second)) shouldBe AppleEventOutcome.APPLIED
            jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE session_id=?", Boolean::class.java, sessionId) shouldBe true
        }
    }

    given("새 User가 생성된 초에 동의 철회가 일어나면") {
        val subject = "same-second-user-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val sessionId = UUID.randomUUID()
        createSession(jdbc, userId, sessionId, now)
        val second = now.truncatedTo(ChronoUnit.SECONDS)
        jdbc.update("UPDATE users SET created_at = ? WHERE id = ?", Timestamp.from(second.plusMillis(500)), userId)

        then("millisecond 차이로 알림을 버리지 않고 세션을 폐기한다") {
            adapter.process(appleEvent(subject, now, "same-user-${UUID.randomUUID()}", AppleAccountEventType.CONSENT_REVOKED)
                .copy(occurredAt = second)) shouldBe AppleEventOutcome.APPLIED
            jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE session_id=?", Boolean::class.java, sessionId) shouldBe true
        }
    }

    given("같은 초의 이메일 변경 알림 뒤에 동의 철회가 도착하면") {
        val subject = "same-second-events-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val sessionId = UUID.randomUUID()
        createSession(jdbc, userId, sessionId, now)
        val second = now.truncatedTo(ChronoUnit.SECONDS)
        val emailEvent = appleEvent(subject, now, "email-${UUID.randomUUID()}", AppleAccountEventType.EMAIL_ENABLED)
            .copy(occurredAt = second)

        then("서로 다른 JTI의 동률 보안 이벤트를 폐기하지 않는다") {
            adapter.process(emailEvent) shouldBe AppleEventOutcome.APPLIED
            adapter.process(emailEvent.copy(notificationId = "revoke-${UUID.randomUUID()}", type = AppleAccountEventType.CONSENT_REVOKED)) shouldBe AppleEventOutcome.APPLIED
            jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE session_id=?", Boolean::class.java, sessionId) shouldBe true
        }
    }

    given("진짜 과거의 동의 철회가 새 Apple 인증 뒤에 도착하면") {
        val subject = "prior-event-${UUID.randomUUID()}"
        val userId = createUser(jdbc, subject)
        val second = now.truncatedTo(ChronoUnit.SECONDS)
        transaction.executeWithoutResult { adapter.recordAuthentication("org.yapp.yappplus", subject, userId, second) }

        then("이전 초의 알림만 과거로 처리하고 새 인증을 유지한다") {
            adapter.process(appleEvent(subject, now, "prior-${UUID.randomUUID()}", AppleAccountEventType.CONSENT_REVOKED)
                .copy(occurredAt = second.minusSeconds(1))) shouldBe AppleEventOutcome.STALE
            jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "ACTIVE"
        }
    }

    given("YAPP에 가입하지 않은 Apple 신원의 이메일 알림") {
        val subject = "unknown-email-${UUID.randomUUID()}"
        val event = appleEvent(subject, now, "unknown-${UUID.randomUUID()}", AppleAccountEventType.EMAIL_DISABLED)

        then("멱등 영수증만 남기고 신원 상태를 계속 보관하지 않는다") {
            adapter.process(event) shouldBe AppleEventOutcome.UNKNOWN_SUBJECT
            jdbc.queryForObject("SELECT COUNT(*) FROM apple_identity_states WHERE oidc_subject=?", Int::class.java, subject) shouldBe 0
            jdbc.queryForObject("SELECT COUNT(*) FROM apple_notification_receipts WHERE jti=?", Int::class.java, event.notificationId) shouldBe 1
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun createUser(jdbc: JdbcTemplate, subject: String): Long = jdbc.queryForObject(
    """INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
       VALUES ('Apple 이벤트 사용자', ?, 'APPLE', ?) RETURNING id""".trimIndent(),
    Long::class.java,
    "+8210${subject.hashCode().toUInt().toString().padStart(8, '0').takeLast(8)}", subject,
)!!

private fun createSession(jdbc: JdbcTemplate, userId: Long, sessionId: UUID, now: Instant) {
    jdbc.update(
        """INSERT INTO auth_sessions(session_id, user_id, access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at)
           VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(),
        sessionId, userId, UUID.randomUUID().toString().replace("-", "").repeat(2),
        UUID.randomUUID().toString().replace("-", "").repeat(2),
        Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)),
    )
}

private fun appleEvent(subject: String, now: Instant, id: String, type: AppleAccountEventType) =
    VerifiedAppleAccountEvent(
        notificationId = id,
        primaryAppId = "org.yapp.yappplus",
        subject = subject,
        type = type,
        issuedAt = now,
        occurredAt = now.minusSeconds(1),
        email = null,
        privateEmail = null,
    )
