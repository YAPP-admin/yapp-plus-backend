package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserWithdrawalPort
import backend.yappplus.user.application.RetainedHistoryPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant

@SpringBootTest(
    classes = [AuthPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "yappplus.auth.token.access-ttl-seconds=3600",
        "yappplus.auth.token.refresh-ttl-seconds=2592000",
    ],
)
@ApplyExtension(SpringExtension::class)
internal class UserWithdrawalIntegrationTest @Autowired constructor(
    private val users: UserPort,
    private val sessions: SessionPort,
    private val authentication: AccessTokenAuthenticationPort,
    private val withdrawal: UserWithdrawalPort,
    private val retainedHistory: RetainedHistoryPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-26T00:00:00Z")
    val identity = OidcIdentity(OidcProvider.KAKAO, "withdrawal-integration-subject", "withdrawal@example.com")
    val createdIds = mutableListOf<Long>()
    val generationIds = mutableListOf<Long>()
    val staffIds = mutableListOf<Long>()

    afterSpec {
        createdIds.forEach { id ->
            jdbc.update("DELETE FROM membership_applications WHERE user_id = ?", id)
            jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM memberships WHERE user_id = ?", id)
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", id)
            jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM members WHERE user_id = ?", id)
            jdbc.update("DELETE FROM users WHERE id = ?", id)
        }
        generationIds.forEach { jdbc.update("DELETE FROM generation_roster_entries WHERE generation_id = ?", it) }
        generationIds.forEach { jdbc.update("DELETE FROM generations WHERE id = ?", it) }
        staffIds.forEach { jdbc.update("DELETE FROM staff WHERE id = ?", it) }
    }

    given("가입 후 발급된 두 세션과 심사 대기 회원") {
        val user = users.create("탈퇴 검증", "+821099990078", identity)
        createdIds += user.id
        val generationId = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '탈퇴 검증 기수', '2026-01-01', '2026-12-31') RETURNING id",
            Long::class.java, user.id + 100000,
        )!!
        generationIds += generationId
        val staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "withdrawal-${user.id}",
        )!!
        staffIds += staffId
        val rosterId = jdbc.queryForObject(
            "INSERT INTO generation_roster_entries (generation_id, name, phone_number, registered_by_staff_id) VALUES (?, '과거 명단 이름', '+821099990178', ?) RETURNING id",
            Long::class.java, generationId, staffId,
        )!!
        jdbc.update(
            "INSERT INTO membership_applications (user_id, generation_id, roster_entry_id, applied_name, applied_phone_number, submitted_at) VALUES (?, ?, ?, '신청 이름', '+821099990278', ?)",
            user.id, generationId, rosterId, java.sql.Timestamp.from(now.minusSeconds(50)),
        )
        val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, user.id)!!
        jdbc.update(
            "INSERT INTO member_review_histories (member_id, event_type, rejection_reason) VALUES (?, 'REJECTED', '보존할 심사 사유')",
            memberId,
        )
        jdbc.update(
            "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', ?, ?)",
            user.id, generationId, java.sql.Timestamp.from(now.minusSeconds(100)), java.sql.Timestamp.from(now.minusSeconds(100)),
        )
        val first = sessions.issue(user.id, now)
        val second = sessions.issue(user.id, now)

        `when`("계정을 탈퇴하면") {
            withdrawal.withdraw(UserId(user.id), now.plusSeconds(1))

            then("두 세션을 모두 폐기하고 개인정보를 비식별화하며 새 가입을 허용한다") {
                authentication.authenticate(first.accessToken, now.plusSeconds(2)) shouldBe null
                authentication.authenticate(second.accessToken, now.plusSeconds(2)) shouldBe null
                users.find(identity.provider, identity.subject) shouldBe null
                jdbc.queryForObject("SELECT deleted_at IS NOT NULL AND name IS NULL AND phone_number IS NULL AND oidc_subject IS NULL AND oidc_email IS NULL FROM users WHERE id = ?", Boolean::class.java, user.id) shouldBe true
                retainedHistory.find(UserId(user.id), 0, 20).map { it.reason } shouldBe listOf("보존할 심사 사유")
                jdbc.queryForObject("SELECT status FROM memberships WHERE user_id = ?", String::class.java, user.id) shouldBe "WITHDRAWN"
                jdbc.queryForObject("SELECT applied_name IS NULL AND applied_phone_number IS NULL FROM membership_applications WHERE user_id = ?", Boolean::class.java, user.id) shouldBe true
                jdbc.queryForObject("SELECT name IS NULL AND phone_number IS NULL FROM generation_roster_entries WHERE id = ?", Boolean::class.java, rosterId) shouldBe true
                val rejoined = users.create("재가입 검증", "+821099990078", identity)
                createdIds += rejoined.id
                (rejoined.id != user.id) shouldBe true
            }
        }
    }
})
