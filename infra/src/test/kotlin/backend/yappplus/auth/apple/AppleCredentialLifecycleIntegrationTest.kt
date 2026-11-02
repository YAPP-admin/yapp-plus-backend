package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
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
import java.time.Instant
import java.util.UUID

@SpringBootTest(
    classes = [AppleCredentialLifecycleIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class AppleCredentialLifecycleIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val transactions: PlatformTransactionManager,
) : BehaviorSpec({
    val now = Instant.now()
    val subject = "credential-${UUID.randomUUID()}"
    val attemptId = UUID.randomUUID()
    val cipher = AppleCredentialCipher("test-key", LifecycleDataKeys())
    val credentials = AppleCredentialPersistence(jdbc, cipher, OidcIdentityLock(jdbc), transactions)
    val outbox = AppleRevokeOutboxPersistence(jdbc, OidcIdentityLock(jdbc), transactions)
    val transaction = TransactionTemplate(transactions)

    given("Apple code 교환에서 얻은 refresh token") {
        credentials.stage(
            attemptId, "org.yapp.yappplus", subject, "org.yapp.yappplus",
            now, "provider-refresh-token", now.plusSeconds(600),
        )

        then("가입 전에는 사용자 ID 없이 암호문으로만 저장한다") {
            jdbc.queryForObject("SELECT user_id IS NULL FROM apple_credentials WHERE attempt_id=?", Boolean::class.java, attemptId) shouldBe true
            val encrypted = jdbc.queryForObject("SELECT encrypted_refresh_token FROM apple_credentials WHERE attempt_id=?", ByteArray::class.java, attemptId)!!
            cipher.decrypt(encrypted, "org.yapp.yappplus", subject) shouldBe "provider-refresh-token"
        }

        `when`("동일 인증 시도를 가입한 사용자에 연결하고 탈퇴 작업에 등록하면") {
            val userId = jdbc.queryForObject(
                "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('Apple 사용자', ?, 'APPLE', ?) RETURNING id",
                Long::class.java, "+8210${subject.hashCode().toUInt().toString().padStart(8, '0').takeLast(8)}", subject,
            )!!
            transaction.execute {
                credentials.attach(attemptId, subject, userId, now.plusSeconds(1))
                credentials.enqueueForUser(userId, subject, now.plusSeconds(2)) shouldBe 1
            }

            then("토큰은 outbox에 한 번만 이동하고 원본은 삭제한다") {
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_credentials WHERE attempt_id=?", Int::class.java, attemptId) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM apple_revoke_outbox WHERE credential_id=?", Int::class.java, attemptId) shouldBe 1
                transaction.execute { credentials.enqueueForUser(userId, subject, now.plusSeconds(3)) } shouldBe 0
            }

            then("worker가 점유한 항목을 성공 처리하면 암호문을 삭제한다") {
                val item = outbox.lease(now.plusSeconds(3), "test-worker", 1).single()
                cipher.decrypt(item.encryptedToken, item.clientId, item.subject) shouldBe "provider-refresh-token"
                outbox.succeed(item, now.plusSeconds(4))
                jdbc.queryForObject(
                    "SELECT encrypted_refresh_token IS NULL FROM apple_revoke_outbox WHERE credential_id=?",
                    Boolean::class.java, attemptId,
                ) shouldBe true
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

private class LifecycleDataKeys : AppleDataKeySource {
    private val clear = ByteArray(32).also(SecureRandom()::nextBytes)
    override fun generate(kmsKeyArn: String): AppleDataKey = AppleDataKey(clear.copyOf(), byteArrayOf(1, 2, 3))
    override fun unwrap(wrapped: ByteArray): ByteArray = clear.copyOf()
}
