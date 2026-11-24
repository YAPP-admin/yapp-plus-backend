package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionTokens
import backend.yappplus.auth.application.UserPort
import backend.yappplus.auth.application.UserRegistrationPersistenceException
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserWithdrawalPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.dao.DataIntegrityViolationException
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
internal class RegistrationAutoApprovalIntegrationTest @Autowired constructor(
    private val completion: RegistrationCompletionPort,
    private val tokens: RegistrationTokenPort,
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val tokenRepository: RegistrationTokenJpaRepository,
    private val identityLock: OidcIdentityLock,
    private val transactionManager: PlatformTransactionManager,
    private val autoApproval: RegistrationAutoApproval,
    private val withdrawal: UserWithdrawalPort,
) : BehaviorSpec({
    val now = Instant.parse("2031-01-02T00:00:00Z")
    val userSelector = "SELECT id FROM users WHERE oidc_subject LIKE 'auto-approval-%'"
    val generationNumber = 19300
    var generationId = 0L
    var staffId = 0L
    val withdrawnUserIds = mutableListOf<Long>()
    val allUserIds = "SELECT id FROM users WHERE oidc_subject LIKE 'auto-approval-%'" // Includes active accounts only.

    fun register(subjectSuffix: String, name: String, phone: String): Long {
        val grant = tokens.issue(OidcIdentity(OidcProvider.KAKAO, "auto-approval-$subjectSuffix", null), now.plusSeconds(600))
        return completion.complete(grant.token, name, phone, now).user.id
    }

    beforeSpec {
        staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES ('auto-approval-test', crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java,
        )!!
        generationId = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '자동 승인 검증', '2031-01-01', '2031-01-10') RETURNING id",
            Long::class.java, generationNumber,
        )!!
    }

    afterSpec {
        val cleanupUserIds = jdbc.queryForList(allUserIds, Long::class.java).filterNotNull() + withdrawnUserIds
        val cleanupIds = cleanupUserIds.distinct().joinToString(", ").ifEmpty { "NULL" }
        val cleanupSelector = "SELECT id FROM users WHERE id IN ($cleanupIds)"
        jdbc.update("DELETE FROM auth_sessions WHERE user_id IN ($cleanupSelector)")
        jdbc.update("DELETE FROM membership_applications WHERE user_id IN ($cleanupSelector)")
        jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN (SELECT id FROM memberships WHERE user_id IN ($cleanupSelector))")
        jdbc.update("DELETE FROM memberships WHERE user_id IN ($cleanupSelector)")
        jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id IN ($cleanupSelector))")
        jdbc.update("DELETE FROM members WHERE user_id IN ($cleanupSelector)")
        jdbc.update("DELETE FROM users WHERE id IN ($cleanupIds)")
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'auto-approval-%'")
        jdbc.update("DELETE FROM generation_roster_registration_rows WHERE registration_id IN (SELECT id FROM generation_roster_registrations WHERE generation_id=?)", generationId)
        jdbc.update("DELETE FROM generation_roster_registrations WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM generation_roster_entries WHERE generation_id = ?", generationId)
        jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
        jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
    }

    given("현재 기수에 네 회원 상태의 AVAILABLE 명단이 있을 때") {
        listOf("PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED").forEachIndexed { index, rosterRole ->
            val phone = "+82109100000${index + 1}"
            val rosterId = jdbc.queryForObject(
                "INSERT INTO generation_roster_entries (generation_id, name, phone_number, position, roster_role, registered_by_staff_id) VALUES (?, ' 자동 회원 ', ?, 'SERVER', ?, ?) RETURNING id",
                Long::class.java, generationId, phone, rosterRole, staffId,
            )!!
            `when`("$rosterRole 명단과 이름·전화번호가 일치해 가입하면") {
                val userId = register("role-$index", "자동 회원", phone)
                then("명단의 최종 상태와 자동 감사 이력을 한 번 저장한다") {
                    jdbc.queryForObject("SELECT review_status FROM members WHERE user_id = ?", String::class.java, userId) shouldBe "APPROVED"
                    jdbc.queryForObject("SELECT review_source FROM members WHERE user_id = ?", String::class.java, userId) shouldBe "AUTOMATIC"
                    jdbc.queryForObject("SELECT reviewed_by_staff_id FROM members WHERE user_id = ?", Long::class.java, userId) shouldBe null
                    jdbc.queryForObject("SELECT status FROM memberships WHERE user_id = ?", String::class.java, userId) shouldBe rosterRole
                    jdbc.queryForObject("SELECT position FROM memberships WHERE user_id = ?", String::class.java, userId) shouldBe "SERVER"
                    jdbc.queryForObject("SELECT status FROM generation_roster_entries WHERE id = ?", String::class.java, rosterId) shouldBe "MATCHED"
                    jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_review_histories h JOIN members m ON m.id=h.member_id WHERE m.user_id=? AND h.event_type='AUTO_APPROVED_WITH_ROSTER' AND h.review_source='AUTOMATIC' AND h.roster_entry_id=? AND h.roster_role_snapshot=? AND h.selected_membership_status=?",
                        Int::class.java, userId, rosterId, rosterRole, rosterRole,
                    ) shouldBe 1
                    jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_review_histories h JOIN members m ON m.id=h.member_id WHERE m.user_id=? AND h.event_type='QUEUED_AFTER_SIGNUP'",
                        Int::class.java, userId,
                    ) shouldBe 0
                }
            }
        }
    }

    given("현재 기수에 명단이 없거나 가입 정보와 불일치할 때") {
        val missingUser = register("missing", "명단 없음", "+821091000010")
        val mismatchPhone = "+821091000011"
        jdbc.update(
            "INSERT INTO generation_roster_entries (generation_id, name, phone_number, position, roster_role, registered_by_staff_id) VALUES (?, '다른 이름', ?, 'PM', 'PLAYER', ?)",
            generationId, mismatchPhone, staffId,
        )
        val mismatchUser = register("mismatch", "가입 이름", mismatchPhone)
        then("가입은 유지하고 두 회원을 수동 심사 대기에 둔다") {
            listOf(missingUser, mismatchUser).forEach { userId ->
                jdbc.queryForObject("SELECT review_status FROM members WHERE user_id = ?", String::class.java, userId) shouldBe "PENDING"
                jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE user_id = ?", Int::class.java, userId) shouldBe 0
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM member_review_histories h JOIN members m ON m.id=h.member_id WHERE m.user_id=? AND h.event_type='QUEUED_AFTER_SIGNUP'",
                    Int::class.java, userId,
                ) shouldBe 1
            }
        }
    }

    given("명단 INSERT와 가입 명단 조회의 커밋 순서가 다를 때") {
        then("조회 부재 뒤 INSERT 커밋이 가입 커밋보다 먼저여도 PENDING이고 반대 순서는 자동 승인한다") {
            val latePhone = "+821091000012"
            val lateGrant = tokens.issue(OidcIdentity(OidcProvider.KAKAO, "auto-approval-late-roster", null), now.plusSeconds(600))
            val lookupFinished = CountDownLatch(1)
            val releaseSignup = CountDownLatch(1)
            val pausedSessions = object : SessionPort by sessions {
                override fun issue(userId: Long, now: Instant): SessionTokens {
                    // Reaching session issue proves the roster lookup already returned absent.
                    lookupFinished.countDown()
                    check(releaseSignup.await(15, TimeUnit.SECONDS))
                    return sessions.issue(userId, now)
                }
            }
            val pausedCompletion = JpaRegistrationCompletionPort(jdbc, tokens, users, pausedSessions,
                tokenRepository, identityLock, transactionManager, autoApproval)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val signup = executor.submit<Long> {
                    pausedCompletion.complete(lateGrant.token, "뒤늦은 명단", latePhone, now).user.id
                }
                check(lookupFinished.await(15, TimeUnit.SECONDS))
                // JdbcTemplate uses another connection; this INSERT commits while signup is still open.
                jdbc.update(
                    "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'뒤늦은 명단',?,'PM','PLAYER',?)",
                    generationId, latePhone, staffId,
                )
                signup.isDone shouldBe false
                releaseSignup.countDown()
                val lateUserId = signup.get(15, TimeUnit.SECONDS)
                jdbc.queryForObject("SELECT review_status FROM members WHERE user_id=?", String::class.java, lateUserId) shouldBe "PENDING"

                val earlyPhone = "+821091000018"
                jdbc.update(
                    "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'미리 등록',?,'PM','PLAYER',?)",
                    generationId, earlyPhone, staffId,
                )
                val earlyUserId = register("early-roster", "미리 등록", earlyPhone)
                jdbc.queryForObject("SELECT review_status FROM members WHERE user_id=?", String::class.java, earlyUserId) shouldBe "APPROVED"
            } finally {
                releaseSignup.countDown()
                executor.shutdownNow()
            }
        }
    }

    given("명단 행이 가입 전에 취소되거나 갱신될 때") {
        val cancelledPhone = "+821091000015"
        jdbc.update(
            "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,status,cancelled_at,registered_by_staff_id) VALUES (?,'취소된 회원',?,'PM','PLAYER','CANCELLED',?,?)",
            generationId, cancelledPhone, java.sql.Timestamp.from(now), staffId,
        )
        val cancelledUser = register("cancelled", "취소된 회원", cancelledPhone)
        val updatedPhone = "+821091000016"
        jdbc.update(
            "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'갱신 전 이름',?,'PM','PLAYER',?)",
            generationId, updatedPhone, staffId,
        )
        jdbc.update(
            "UPDATE generation_roster_entries SET name='갱신 후 이름',position='DESIGN',roster_role='DEFERRED' WHERE generation_id=? AND phone_number=?",
            generationId, updatedPhone,
        )
        val updatedUser = register("updated", "갱신 후 이름", updatedPhone)
        then("취소 행은 소비하지 않고 갱신된 이름·직군·상태만 승인한다") {
            jdbc.queryForObject("SELECT review_status FROM members WHERE user_id=?", String::class.java, cancelledUser) shouldBe "PENDING"
            jdbc.queryForObject("SELECT status FROM memberships WHERE user_id=?", String::class.java, updatedUser) shouldBe "DEFERRED"
            jdbc.queryForObject("SELECT position FROM memberships WHERE user_id=?", String::class.java, updatedUser) shouldBe "DESIGN"
        }
    }

    given("명단 자동 승인 회원이 탈퇴한 뒤 새 계정으로 재가입할 때") {
        then("기존 명단과 등록 snapshot을 비식별화하고 새 AVAILABLE 명단만 새 계정에 연결한다") {
            val phone = "+821091000019"
            val oldRosterId = jdbc.queryForObject(
                "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'재가입 회원',?,'PM','PLAYER',?) RETURNING id",
                Long::class.java, generationId, phone, staffId,
            )!!
            val registrationId = jdbc.queryForObject(
                "INSERT INTO generation_roster_registrations (generation_id,registered_by_staff_id,registered_at,row_count) VALUES (?,?,?,1) RETURNING id",
                Long::class.java, generationId, staffId, java.sql.Timestamp.from(now),
            )!!
            jdbc.update(
                "INSERT INTO generation_roster_registration_rows (registration_id,roster_entry_id,client_row_id,action,after_name,after_phone_number,after_position,after_role,changed_by_staff_id,changed_at) VALUES (?,?,'withdrawal-copy','CREATED','재가입 회원',?,'PM','PLAYER',?,?)",
                registrationId, oldRosterId, phone, staffId, java.sql.Timestamp.from(now),
            )
            val oldUserId = register("withdrawn-original", "재가입 회원", phone)
            withdrawnUserIds += oldUserId
            withdrawal.withdraw(UserId(oldUserId), now.plusSeconds(1))
            jdbc.queryForObject("SELECT name FROM generation_roster_entries WHERE id=?", String::class.java, oldRosterId) shouldBe null
            jdbc.queryForObject("SELECT phone_number FROM generation_roster_entries WHERE id=?", String::class.java, oldRosterId) shouldBe null
            jdbc.queryForObject("SELECT after_name FROM generation_roster_registration_rows WHERE roster_entry_id=?", String::class.java, oldRosterId) shouldBe null
            jdbc.queryForObject("SELECT after_phone_number FROM generation_roster_registration_rows WHERE roster_entry_id=?", String::class.java, oldRosterId) shouldBe null
            jdbc.queryForObject("SELECT phone_number FROM users WHERE id=?", String::class.java, oldUserId) shouldBe null
            jdbc.queryForObject("SELECT status FROM memberships WHERE user_id=?", String::class.java, oldUserId) shouldBe "WITHDRAWN"

            val newRosterId = jdbc.queryForObject(
                "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'재가입 회원',?,'DESIGN','OB',?) RETURNING id",
                Long::class.java, generationId, phone, staffId,
            )!!
            val newUserId = register("withdrawn-new", "재가입 회원", phone)
            (newUserId != oldUserId) shouldBe true
            jdbc.queryForObject("SELECT status FROM memberships WHERE user_id=?", String::class.java, newUserId) shouldBe "OB"
            jdbc.queryForObject("SELECT roster_entry_id FROM member_review_histories h JOIN members m ON m.id=h.member_id WHERE m.user_id=? AND h.event_type='AUTO_APPROVED_WITH_ROSTER'", Long::class.java, oldUserId) shouldBe oldRosterId
            jdbc.queryForObject("SELECT roster_entry_id FROM member_review_histories h JOIN members m ON m.id=h.member_id WHERE m.user_id=? AND h.event_type='AUTO_APPROVED_WITH_ROSTER'", Long::class.java, newUserId) shouldBe newRosterId
            jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE user_id=? AND status<>'WITHDRAWN'", Int::class.java, oldUserId) shouldBe 0
        }
    }

    given("명단 일치 후 세션 저장이 실패할 때") {
        val phone = "+821091000017"
        val rosterId = jdbc.queryForObject(
            "INSERT INTO generation_roster_entries (generation_id,name,phone_number,position,roster_role,registered_by_staff_id) VALUES (?,'롤백 회원',?,'PM','PLAYER',?) RETURNING id",
            Long::class.java, generationId, phone, staffId,
        )!!
        val grant = tokens.issue(OidcIdentity(OidcProvider.KAKAO, "auto-approval-session-failure", null), now.plusSeconds(600))
        val failingSessions = object : SessionPort by sessions {
            override fun issue(userId: Long, now: Instant): SessionTokens {
                sessions.issue(userId, now)
                error("세션 저장 뒤 실패")
            }
        }
        val failingCompletion = JpaRegistrationCompletionPort(jdbc, tokens, users, failingSessions, tokenRepository,
            identityLock, transactionManager, autoApproval)
        then("User·Member·Membership·명단 소비·감사·세션이 모두 롤백되고 토큰으로 재시도된다") {
            shouldThrow<UserRegistrationPersistenceException> {
                failingCompletion.complete(grant.token, "롤백 회원", phone, now)
            }
            jdbc.queryForObject("SELECT status FROM generation_roster_entries WHERE id=?", String::class.java, rosterId) shouldBe "AVAILABLE"
            jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE oidc_subject='auto-approval-session-failure'", Int::class.java) shouldBe 0
            val userId = completion.complete(grant.token, "롤백 회원", phone, now).user.id
            jdbc.queryForObject("SELECT review_status FROM members WHERE user_id=?", String::class.java, userId) shouldBe "APPROVED"
        }
    }

    given("현재 활동 기수가 없는 날짜에 가입할 때") {
        val grant = tokens.issue(OidcIdentity(OidcProvider.KAKAO, "auto-approval-no-generation", null), now.plusSeconds(86_400 * 31))
        val userId = completion.complete(grant.token, "기수 없음", "+821091000013", now.plusSeconds(86_400 * 30)).user.id
        then("가입은 완료되고 명단 승인 없이 PENDING으로 남는다") {
            jdbc.queryForObject("SELECT review_status FROM members WHERE user_id=?", String::class.java, userId) shouldBe "PENDING"
        }
    }

    given("같은 AVAILABLE 명단에 서로 다른 OIDC 가입이 동시에 도착할 때") {
        val phone = "+821091000014"
        val rosterId = jdbc.queryForObject(
            "INSERT INTO generation_roster_entries (generation_id, name, phone_number, position, roster_role, registered_by_staff_id) VALUES (?, '동시 가입자', ?, 'PM', 'PLAYER', ?) RETURNING id",
            Long::class.java, generationId, phone, staffId,
        )!!
        val grants = (1..2).map { index ->
            tokens.issue(OidcIdentity(OidcProvider.KAKAO, "auto-approval-race-$index", null), now.plusSeconds(600))
        }
        then("계정과 명단 자동 승인은 한 건만 커밋된다") {
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val results = grants.map { grant ->
                    executor.submit<Boolean> {
                        start.await()
                        runCatching { completion.complete(grant.token, "동시 가입자", phone, now) }.isSuccess
                    }
                }
                start.countDown()
                results.count { it.get(15, TimeUnit.SECONDS) } shouldBe 1
                jdbc.queryForObject("SELECT status FROM generation_roster_entries WHERE id=?", String::class.java, rosterId) shouldBe "MATCHED"
                jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE phone_number=?", Int::class.java, phone) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM member_review_histories WHERE roster_entry_id=? AND event_type='AUTO_APPROVED_WITH_ROSTER'", Int::class.java, rosterId) shouldBe 1
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("V37 심사 출처와 감사 제약") {
        then("자동 출처에 Staff 처리자를 섞은 감사 행을 거부한다") {
            val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id IN ($userSelector) ORDER BY id LIMIT 1", Long::class.java)!!
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update(
                    "INSERT INTO member_review_histories (member_id,event_type,review_source,reviewed_by_staff_id,role,generation_id,roster_entry_id,roster_role_snapshot,selected_membership_status,position) VALUES (?,'AUTO_APPROVED_WITH_ROSTER','AUTOMATIC',?,'PLAYER',?,(SELECT id FROM generation_roster_entries WHERE generation_id=? LIMIT 1),'PLAYER','PLAYER','PM')",
                    memberId, staffId, generationId, generationId,
                )
            }
        }
        then("APPROVED 회원과 수동 심사 이력의 NULL 출처를 거부한다") {
            val approvedMemberId = jdbc.queryForObject(
                "SELECT m.id FROM members m JOIN users u ON u.id=m.user_id WHERE u.oidc_subject='auto-approval-role-0'",
                Long::class.java,
            )!!
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("UPDATE members SET review_source=NULL WHERE id=?", approvedMemberId)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update(
                    "INSERT INTO member_review_histories (member_id,event_type,reviewed_by_staff_id) VALUES (?,'APPROVED_MANUALLY',?)",
                    approvedMemberId, staffId,
                )
            }
        }
    }
})
