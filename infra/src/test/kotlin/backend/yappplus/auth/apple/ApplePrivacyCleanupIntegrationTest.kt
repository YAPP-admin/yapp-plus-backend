package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import backend.yappplus.user.UserId
import backend.yappplus.user.persistence.JdbcUserWithdrawalAdapter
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
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(
    classes = [ApplePrivacyCleanupIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class ApplePrivacyCleanupIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val manager: PlatformTransactionManager,
) : BehaviorSpec({
    val now = Instant.now()
    val old = now.minusSeconds(8L * 24 * 3_600)
    val appId = "org.yapp.yappplus"
    val lock = OidcIdentityLock(jdbc)
    val cipher = AppleCredentialCipher("test-key", PrivacyDataKeys())
    val credentials = AppleCredentialPersistence(jdbc, cipher, lock, manager)
    val cleanup = ApplePrivacyCleanup(jdbc, lock, manager)

    given("Apple 토큰이 없는 User가 명시적으로 YAPP 탈퇴하면") {
        val subject = "no-token-withdrawal-${UUID.randomUUID()}"
        val userId = privacyUser(jdbc, subject)
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, user_id, generation_started_at) VALUES (?, ?, ?, ?)",
            appId, subject, userId, Timestamp.from(old.minusSeconds(60)),
        )
        val withdrawal = JdbcUserWithdrawalAdapter(jdbc, manager, credentials)

        `when`("탈퇴 후 보관 기한이 지나면") {
            withdrawal.withdraw(UserId(userId), old)
            val unboundAt = jdbc.queryForObject("SELECT unbound_at FROM apple_identity_states WHERE oidc_subject=?", Timestamp::class.java, subject)!!.toInstant()
            (unboundAt.isAfter(old)) shouldBe true
            cleanup.runOnce(unboundAt.plusSeconds(8L * 24 * 3_600))

            then("사용자에 연결되지 않은 Apple subject 상태를 삭제한다") {
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_identity_states WHERE oidc_subject=?", Int::class.java, subject) shouldBe 0
            }
        }
    }

    given("탈퇴한 Apple 신원의 미만료 인증 시도가 남아 있으면") {
        val subject = "pending-privacy-${UUID.randomUUID()}"
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status, unbound_at) VALUES (?, ?, 'REVOKED', ?)",
            appId, subject, Timestamp.from(old),
        )
        credentials.stage(UUID.randomUUID(), appId, subject, appId, now.minusSeconds(60), "pending-token", now.plusSeconds(600))

        then("정리 작업이 미연결 토큰의 subject 상태를 유지한다") {
            cleanup.runOnce(now)
            jdbc.queryForObject("SELECT COUNT(*) FROM apple_identity_states WHERE oidc_subject=?", Int::class.java, subject) shouldBe 1
        }
    }

    given("철회 완료 기록과 JWS 영수증이 있는 탈퇴 신원") {
        val subject = "receipt-privacy-${UUID.randomUUID()}"
        val revokeId = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status, unbound_at, last_revoke_completed_at) VALUES (?, ?, 'REVOKED', ?, ?)",
            appId, subject, Timestamp.from(old), Timestamp.from(old),
        )
        jdbc.update(
            """INSERT INTO apple_revoke_outbox(id, credential_id, primary_app_id, client_id, oidc_subject,
               state, attempts, completed_at) VALUES (?, ?, ?, ?, ?, 'SUCCEEDED', 1, ?)""".trimIndent(),
            revokeId, UUID.randomUUID(), appId, appId, subject, Timestamp.from(old),
        )
        val receiptId = "privacy-${UUID.randomUUID()}"
        jdbc.update(
            """INSERT INTO apple_notification_receipts(jti, primary_app_id, oidc_subject, event_type, event_time, outcome, processed_at)
               VALUES (?, ?, ?, 'consent-revoked', ?, 'APPLIED', ?)""".trimIndent(),
            receiptId, appId, subject, Timestamp.from(old), Timestamp.from(old),
        )

        `when`("7일 subject 보관 기한과 31일 재전송 보관 기한이 각각 지나면") {
            cleanup.runOnce(now)

            then("완료 outbox와 영수증의 subject 연결은 지우고 31일 뒤 JTI도 삭제한다") {
                jdbc.queryForObject("SELECT oidc_subject IS NULL FROM apple_revoke_outbox WHERE id=?", Boolean::class.java, revokeId) shouldBe true
                jdbc.queryForObject("SELECT oidc_subject IS NULL FROM apple_notification_receipts WHERE jti=?", Boolean::class.java, receiptId) shouldBe true
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_identity_states WHERE oidc_subject=?", Int::class.java, subject) shouldBe 0
                cleanup.runOnce(old.plusSeconds(32L * 24 * 3_600))
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_notification_receipts WHERE jti=?", Int::class.java, receiptId) shouldBe 0
            }
        }
    }

    given("새 User가 같은 Apple 신원에 연결된 뒤 옛 보관 기한이 지나면") {
        val subject = "new-generation-privacy-${UUID.randomUUID()}"
        val userId = privacyUser(jdbc, subject)
        val newGeneration = old.plusSeconds(1_000)
        jdbc.update(
            """INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status, user_id, generation_started_at,
               unbound_at, last_revoke_completed_at, reactivation_not_before, last_event_at)
               VALUES (?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?)""".trimIndent(),
            appId, subject, userId, Timestamp.from(newGeneration), Timestamp.from(old),
            Timestamp.from(old), Timestamp.from(old.plusSeconds(300)), Timestamp.from(old),
        )

        then("옛 watermark만 지우고 새 User와 Apple subject 연결은 보존한다") {
            cleanup.runOnce(now)
            jdbc.queryForObject("SELECT user_id FROM apple_identity_states WHERE oidc_subject=?", Long::class.java, subject) shouldBe userId
            jdbc.queryForObject("SELECT unbound_at IS NULL FROM apple_identity_states WHERE oidc_subject=?", Boolean::class.java, subject) shouldBe true
        }
    }

    given("옛 Apple 상태 정리와 새 User 등록이 동시에 실행되면") {
        val subject = "concurrent-privacy-${UUID.randomUUID()}"
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status, unbound_at) VALUES (?, ?, 'REVOKED', ?)",
            appId, subject, Timestamp.from(old),
        )
        val pool = Executors.newFixedThreadPool(2)
        val bound = CountDownLatch(1)
        val release = CountDownLatch(1)

        try {
            val signup = pool.submit<Long> {
                TransactionTemplate(manager).execute {
                    lock.acquire(backend.yappplus.user.OidcProvider.APPLE, subject)
                    val userId = privacyUser(jdbc, subject)
                    jdbc.update(
                        "UPDATE apple_identity_states SET user_id = ?, generation_started_at = ?, status = 'ACTIVE' WHERE oidc_subject = ?",
                        userId, Timestamp.from(now), subject,
                    )
                    bound.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    userId
                }
            }
            bound.await(5, TimeUnit.SECONDS) shouldBe true
            val cleanupResult = pool.submit<Int> { cleanup.runOnce(now) }
            release.countDown()
            val userId = signup.get(10, TimeUnit.SECONDS)
            cleanupResult.get(10, TimeUnit.SECONDS)

            then("정리 작업이 새 User 연결을 삭제하지 않는다") {
                jdbc.queryForObject("SELECT user_id FROM apple_identity_states WHERE oidc_subject=?", Long::class.java, subject) shouldBe userId
            }
        } finally {
            pool.shutdownNow()
        }
    }

    given("Apple 계정 삭제로 영구 차단된 신원") {
        val subject = "blocked-privacy-${UUID.randomUUID()}"
        jdbc.update(
            "INSERT INTO apple_identity_states(primary_app_id, oidc_subject, status, unbound_at) VALUES (?, ?, 'PERMANENTLY_BLOCKED', ?)",
            appId, subject, Timestamp.from(old),
        )

        then("YAPP 탈퇴 보관 기한이 지나도 Apple 영구 차단 표지를 유지한다") {
            cleanup.runOnce(now)
            jdbc.queryForObject("SELECT status FROM apple_identity_states WHERE oidc_subject=?", String::class.java, subject) shouldBe "PERMANENTLY_BLOCKED"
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

private fun privacyUser(jdbc: JdbcTemplate, subject: String): Long = jdbc.queryForObject(
    "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('개인정보 정리 사용자', ?, 'APPLE', ?) RETURNING id",
    Long::class.java, "+8210${subject.hashCode().toUInt().toString().padStart(8, '0').takeLast(8)}", subject,
)!!

private class PrivacyDataKeys : AppleDataKeySource {
    private val clear = ByteArray(32).also(SecureRandom()::nextBytes)
    override fun generate(kmsKeyArn: String): AppleDataKey = AppleDataKey(clear.copyOf(), byteArrayOf(1, 2, 3))
    override fun unwrap(wrapped: ByteArray): ByteArray = clear.copyOf()
}
