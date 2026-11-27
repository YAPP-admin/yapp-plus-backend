package backend.yappplus.auth.apple

import backend.yappplus.auth.application.AppleRevokePendingException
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
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(
    classes = [AppleRevokeGateIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class AppleRevokeGateIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val manager: PlatformTransactionManager,
) : BehaviorSpec({
    val base = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(60)
    val appId = "org.yapp.yappplus"
    val lock = OidcIdentityLock(jdbc)
    val transaction = TransactionTemplate(manager)
    val cipher = AppleCredentialCipher("test-key", GateDataKeys())
    val credentials = AppleCredentialPersistence(jdbc, cipher, lock, manager)
    val outbox = AppleRevokeOutboxPersistence(jdbc, lock, manager)
    val events = AppleAccountEventPersistence(jdbc, lock, manager, Clock.fixed(base.plusSeconds(305), ZoneOffset.UTC))

    fun queueWithdrawnCredential(subject: String, token: String) {
        val attempt = UUID.randomUUID()
        val userId = gateUser(jdbc, subject)
        credentials.stage(attempt, appId, subject, appId, base, token, base.plusSeconds(600))
        transaction.executeWithoutResult {
            credentials.attach(attempt, subject, userId, base.plusSeconds(1))
            credentials.enqueueForUser(userId, subject, base.plusSeconds(2)) shouldBe 1
            jdbc.update("UPDATE users SET oidc_subject = NULL, deleted_at = ? WHERE id = ?", java.sql.Timestamp.from(base.plusSeconds(2)), userId)
        }
    }

    given("탈퇴한 Apple User의 옛 refresh token 철회") {
        val subject = "old-revoke-${UUID.randomUUID()}"
        val attempt = UUID.randomUUID()
        val oldUserId = gateUser(jdbc, subject)
        credentials.stage(attempt, appId, subject, appId, base, "old-refresh-token", base.plusSeconds(600))
        transaction.executeWithoutResult {
            credentials.attach(attempt, subject, oldUserId, base.plusSeconds(1))
            credentials.enqueueForUser(oldUserId, subject, base.plusSeconds(2)) shouldBe 1
            jdbc.update("UPDATE users SET oidc_subject = NULL, deleted_at = ? WHERE id = ?", java.sql.Timestamp.from(base.plusSeconds(2)), oldUserId)
            jdbc.update("UPDATE apple_identity_states SET user_id = NULL, generation_started_at = NULL WHERE oidc_subject = ?", subject)
        }

        `when`("철회가 아직 대기 중이면") {
            shouldThrow<AppleRevokePendingException> {
                transaction.executeWithoutResult { events.assertRevokeClear(appId, subject, base.plusSeconds(3), base.plusSeconds(3)) }
            }

            then("철회 완료 후에도 새 ID Token과 서버 판단이 같은 안전 시각을 넘어야 한다") {
                val leased = outbox.lease(base.plusSeconds(3), "gate-worker", 1).single()
                outbox.succeed(leased, base.plusSeconds(4))
                val cutoff = base.plusSeconds(304)
                jdbc.queryForObject("SELECT reactivation_not_before FROM apple_identity_states WHERE oidc_subject = ?", java.sql.Timestamp::class.java, subject)!!.toInstant() shouldBe cutoff
                shouldThrow<AppleRevokePendingException> {
                    transaction.executeWithoutResult { events.assertRevokeClear(appId, subject, cutoff, cutoff.plusSeconds(1)) }
                }
                transaction.executeWithoutResult { events.assertRevokeClear(appId, subject, cutoff.plusSeconds(1), cutoff.plusSeconds(1)) }
            }
        }
    }

    given("가입에 연결되지 않은 Apple 인증 시도의 refresh token") {
        val subject = "pending-revoke-${UUID.randomUUID()}"
        val attempt = UUID.randomUUID()
        credentials.stage(attempt, appId, subject, appId, base, "unbound-refresh-token", base.plusSeconds(600))
        val newUserId = gateUser(jdbc, subject)
        transaction.executeWithoutResult { events.recordAuthentication(appId, subject, newUserId, base.plusSeconds(1)) }

        `when`("다른 가입이 먼저 완료되고 이전 시도가 10분 뒤 만료되면") {
            transaction.executeWithoutResult { credentials.purgeExpiredPending(base.plusSeconds(601), 10) shouldBe 1 }

            then("이전 미가입 토큰을 외부 철회하지 않고 새 User를 유지한다") {
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_revoke_outbox WHERE oidc_subject = ?", Long::class.java, subject) shouldBe 0L
                jdbc.queryForObject("SELECT user_id FROM apple_identity_states WHERE oidc_subject = ?", Long::class.java, subject) shouldBe newUserId
                transaction.executeWithoutResult { events.assertRevokeClear(appId, subject, base.plusSeconds(602), base.plusSeconds(602)) }
            }
        }
    }

    given("옛 토큰 철회 뒤 새로 등록한 Apple User") {
        val subject = "generation-revoke-${UUID.randomUUID()}"
        queueWithdrawnCredential(subject, "generation-refresh-token")
        outbox.succeed(outbox.lease(base.plusSeconds(602), "generation-worker", 1).single(), base.plusSeconds(603))
        val cutoff = base.plusSeconds(903)
        val reactivatedEvents = AppleAccountEventPersistence(jdbc, lock, manager, Clock.fixed(cutoff.plusSeconds(1), ZoneOffset.UTC))
        val userId = gateUser(jdbc, subject)
        transaction.executeWithoutResult { reactivatedEvents.recordAuthentication(appId, subject, userId, cutoff.plusSeconds(1)) }

        `when`("옛 철회 알림이 새 가입 뒤 지연 도착하면") {
            val oldEvent = VerifiedAppleAccountEvent(
                "old-event-${UUID.randomUUID()}", appId, subject, AppleAccountEventType.CONSENT_REVOKED,
                cutoff.plusSeconds(2), base.plusSeconds(604), null, null,
            )
            reactivatedEvents.process(oldEvent) shouldBe AppleEventOutcome.STALE

            then("새 User는 활성 상태를 유지하고 실제 새 철회 알림만 적용한다") {
                jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "ACTIVE"
                reactivatedEvents.process(oldEvent.copy(notificationId = "fresh-event-${UUID.randomUUID()}", occurredAt = cutoff.plusSeconds(2))) shouldBe
                    AppleEventOutcome.APPLIED
                jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "REVOKED"
            }
        }
    }

    given("두 Apple 철회 항목을 두 worker가 동시에 점유하면") {
        val subjects = List(2) { "parallel-revoke-${UUID.randomUUID()}" }
        subjects.forEach { subject -> queueWithdrawnCredential(subject, "parallel-token") }
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)

        try {
            val claims = (1..2).map { worker ->
                pool.submit<LeasedAppleRevoke> {
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    outbox.lease(base.plusSeconds(602), "parallel-$worker", 1).single()
                }
            }
            ready.await(5, TimeUnit.SECONDS) shouldBe true
            start.countDown()
            val first = claims[0].get(10, TimeUnit.SECONDS)
            val second = claims[1].get(10, TimeUnit.SECONDS)

            then("같은 항목을 중복 점유하지 않고 만료 lease만 재점유한다") {
                (first.id != second.id) shouldBe true
                outbox.lease(base.plusSeconds(603), "too-early", 2).size shouldBe 0
                outbox.succeed(first, base.plusSeconds(604))
                val reclaimed = outbox.lease(base.plusSeconds(723), "reclaimer", 1).single()
                reclaimed.id shouldBe second.id
                outbox.succeed(reclaimed, base.plusSeconds(724))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    given("Apple 철회가 반복적으로 실패하면") {
        val subject = "retry-revoke-${UUID.randomUUID()}"
        queueWithdrawnCredential(subject, "retry-token")
        var due = base.plusSeconds(602)

        `when`("재시도 횟수가 상한에 도달하면") {
            repeat(AppleRevokeOutboxPersistence.MAX_ATTEMPTS) { index ->
                val row = outbox.lease(due, "retry-$index", 1).single()
                outbox.retry(row, due.plusSeconds(1), "provider_400_unclassified")
                due = due.plusSeconds(3_601)
            }

            then("성공으로 위장하지 않고 실패 코드와 암호문을 한시 보존한다") {
                jdbc.queryForObject("SELECT state FROM apple_revoke_outbox WHERE oidc_subject=?", String::class.java, subject) shouldBe "TERMINAL"
                jdbc.queryForObject("SELECT last_error_code FROM apple_revoke_outbox WHERE oidc_subject=?", String::class.java, subject) shouldBe
                    "provider_400_unclassified"
                jdbc.queryForObject("SELECT encrypted_refresh_token IS NOT NULL FROM apple_revoke_outbox WHERE oidc_subject=?", Boolean::class.java, subject) shouldBe true
                outbox.purgeTerminalTokens(due.plusSeconds(8 * 24 * 3_600L)) shouldBe 1
                jdbc.queryForObject("SELECT encrypted_refresh_token IS NULL FROM apple_revoke_outbox WHERE oidc_subject=?", Boolean::class.java, subject) shouldBe true
            }
        }
    }

    given("최종 실패한 옛 토큰을 운영자가 재전송하려 하면") {
        val subject = "manual-requeue-${UUID.randomUUID()}"
        queueWithdrawnCredential(subject, "manual-token")
        val leased = outbox.lease(base.plusSeconds(602), "terminal-worker", 1).single()
        outbox.terminal(leased, base.plusSeconds(603), "operator_review")
        val userId = gateUser(jdbc, subject)
        val cutoff = base.plusSeconds(903)
        val afterCutoff = AppleAccountEventPersistence(jdbc, lock, manager, Clock.fixed(cutoff.plusSeconds(1), ZoneOffset.UTC))
        transaction.executeWithoutResult { afterCutoff.recordAuthentication(appId, subject, userId, cutoff.plusSeconds(1)) }
        val sessionId = UUID.randomUUID()
        jdbc.update(
            """INSERT INTO auth_sessions(session_id, user_id, access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at)
               VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(),
            sessionId, userId, UUID.randomUUID().toString().replace("-", "").repeat(2),
            UUID.randomUUID().toString().replace("-", "").repeat(2),
            java.sql.Timestamp.from(cutoff.plusSeconds(3_600)), java.sql.Timestamp.from(cutoff.plusSeconds(7_200)),
        )

        `when`("같은 Apple 신원의 terminal 항목을 다시 대기열에 넣으면") {
            outbox.requeueTerminal(leased.id, cutoff.plusSeconds(2)) shouldBe true

            then("새 User 세션을 먼저 폐기하고 재인증 게이트를 닫는다") {
                jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE session_id=?", Boolean::class.java, sessionId) shouldBe true
                jdbc.queryForObject("SELECT state FROM apple_revoke_outbox WHERE id=?", String::class.java, leased.id) shouldBe "READY"
                shouldThrow<AppleRevokePendingException> {
                    transaction.executeWithoutResult { afterCutoff.assertRevokeClear(appId, subject, cutoff.plusSeconds(3), cutoff.plusSeconds(3)) }
                }
            }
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

private fun gateUser(jdbc: JdbcTemplate, subject: String): Long = jdbc.queryForObject(
    "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('Apple 게이트 사용자', ?, 'APPLE', ?) RETURNING id",
    Long::class.java, "+8210${subject.hashCode().toUInt().toString().padStart(8, '0').takeLast(8)}", subject,
)!!

private class GateDataKeys : AppleDataKeySource {
    private val clear = ByteArray(32).also(SecureRandom()::nextBytes)
    override fun generate(kmsKeyArn: String): AppleDataKey = AppleDataKey(clear.copyOf(), byteArrayOf(1, 2, 3))
    override fun unwrap(wrapped: ByteArray): ByteArray = clear.copyOf()
}
