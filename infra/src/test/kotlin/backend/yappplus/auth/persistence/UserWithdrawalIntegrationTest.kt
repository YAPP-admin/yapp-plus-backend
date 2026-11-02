package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoNotEligibleException
import backend.yappplus.attendance.application.TeamPhotoPort
import backend.yappplus.attendance.application.TeamPhotoSubmitCommand
import backend.yappplus.attendance.application.TeamPhotoUnavailableException
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.post.application.UserPostNotFoundException
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserWithdrawalPort
import backend.yappplus.user.application.RetainedHistoryPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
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
internal class UserWithdrawalIntegrationTest @Autowired constructor(
    private val users: UserPort,
    private val sessions: SessionPort,
    private val registrations: RegistrationTokenPort,
    private val authentication: AccessTokenAuthenticationPort,
    private val decision: AuthenticationDecisionPort,
    private val withdrawal: UserWithdrawalPort,
    private val retainedHistory: RetainedHistoryPort,
    private val photos: TeamPhotoPort,
    private val postAccess: UserPostAccessPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-26T00:00:00Z")
    val identity = OidcIdentity(OidcProvider.KAKAO, "withdrawal-integration-subject", "withdrawal@example.com")
    val createdIds = mutableListOf<Long>()
    val generationIds = mutableListOf<Long>()
    val staffIds = mutableListOf<Long>()
    val postIds = mutableListOf<Long>()
    val sessionIds = mutableListOf<Long>()
    val teamIds = mutableListOf<Long>()

    afterSpec {
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'withdrawal-%'")
        createdIds.forEach { id ->
            jdbc.update("DELETE FROM team_attendance_photo_members WHERE membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM team_attendance_photos WHERE uploader_membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE uploader_membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM membership_applications WHERE user_id = ?", id)
            jdbc.update("DELETE FROM post_recipients WHERE user_id = ?", id)
            jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM memberships WHERE user_id = ?", id)
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", id)
            jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM members WHERE user_id = ?", id)
            jdbc.update("DELETE FROM users WHERE id = ?", id)
        }
        postIds.forEach { jdbc.update("DELETE FROM posts WHERE id = ?", it) }
        sessionIds.forEach { jdbc.update("DELETE FROM sessions WHERE id = ?", it) }
        teamIds.forEach { jdbc.update("DELETE FROM teams WHERE id = ?", it) }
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
        val unrelatedRosterId = jdbc.queryForObject(
            "INSERT INTO generation_roster_entries (generation_id, name, phone_number, registered_by_staff_id) VALUES (?, '과거 명단 이름', '+821099990378', ?) RETURNING id",
            Long::class.java, generationId, staffId,
        )!!
        val other = users.create("다른 사용자", "+821099990478", OidcIdentity(OidcProvider.APPLE, "withdrawal-other-subject", null))
        createdIds += other.id
        jdbc.update(
            "INSERT INTO membership_applications (user_id, generation_id, roster_entry_id, applied_name, applied_phone_number, submitted_at) VALUES (?, ?, ?, '신청 이름', '+821099990278', ?)",
            user.id, generationId, rosterId, java.sql.Timestamp.from(now.minusSeconds(50)),
        )
        jdbc.update(
            "INSERT INTO membership_applications (user_id, generation_id, applied_name, applied_phone_number, submitted_at) VALUES (?, ?, '다른 신청자', '+821099990478', ?)",
            other.id, generationId, java.sql.Timestamp.from(now.minusSeconds(50)),
        )
        val otherMemberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, other.id)!!
        jdbc.update(
            "INSERT INTO member_review_histories (member_id, event_type, review_source, reviewed_by_staff_id, generation_id, roster_entry_id) VALUES (?, 'APPROVED_WITH_ROSTER', 'STAFF', ?, ?, ?)",
            otherMemberId, staffId, generationId, rosterId,
        )
        val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, user.id)!!
        jdbc.update(
            "INSERT INTO member_review_histories (member_id, event_type, review_source, reviewed_by_staff_id, rejection_reason) VALUES (?, 'REJECTED', 'STAFF', ?, '보존할 심사 사유')",
            memberId, staffId,
        )
        jdbc.update(
            "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', ?, ?)",
            user.id, generationId, java.sql.Timestamp.from(now.minusSeconds(100)), java.sql.Timestamp.from(now.minusSeconds(100)),
        )
        val postId = jdbc.queryForObject(
            """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group, title, content_markdown, published_at, created_at, updated_at)
               VALUES (?, ?, 'SESSION', 'GROUP', 'PLAYER', '탈퇴 검증 공지', '본문', ?, ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, staffId, java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now),
        )!!
        postIds += postId
        jdbc.update("INSERT INTO post_recipients (post_id, user_id, name_at_publish) VALUES (?, ?, '복제된 이름')", postId, user.id)
        val teamId = jdbc.queryForObject("INSERT INTO teams (generation_id, name) VALUES (?, '탈퇴 검증 팀') RETURNING id", Long::class.java, generationId)!!
        teamIds += teamId
        val sessionId = jdbc.queryForObject(
            "INSERT INTO sessions (generation_id, name, session_type, starts_at, ends_at) VALUES (?, '탈퇴 검증 모임', 'TEAM', ?, ?) RETURNING id",
            Long::class.java, generationId, java.sql.Timestamp.from(now.minusSeconds(100)), java.sql.Timestamp.from(now.plusSeconds(100)),
        )!!
        sessionIds += sessionId
        val membershipId = jdbc.queryForObject("SELECT id FROM memberships WHERE user_id = ?", Long::class.java, user.id)!!
        val uploadId = jdbc.queryForObject(
            """INSERT INTO team_attendance_photo_uploads (generation_id, session_id, team_id, uploader_membership_id,
                image_key, content_type, size_bytes, checksum_sha256, expires_at)
                VALUES (?, ?, ?, ?, ?, 'image/png', 100, 'checksum', ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, sessionId, teamId, membershipId, "withdrawal-photo-${user.id}", java.sql.Timestamp.from(now.plusSeconds(900)),
        )!!
        val photoId = jdbc.queryForObject(
            """INSERT INTO team_attendance_photos (upload_id, generation_id, session_id, team_id, uploader_membership_id,
                image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at, status, decision_at, decision_reason)
                VALUES (?, ?, ?, ?, ?, ?, 'version-1', 'image/png', 100, 'checksum', ?, ?, 'REJECTED', ?, '보존할 사진 판단 사유') RETURNING id""".trimIndent(),
            Long::class.java, uploadId, generationId, sessionId, teamId, membershipId, "withdrawal-photo-${user.id}",
            java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now),
        )!!
        jdbc.update("INSERT INTO team_attendance_photo_members (photo_id, membership_id, user_name, selected) VALUES (?, ?, '사진 속 이름', true)", photoId, membershipId)
        val priorPutKey = "pre-withdrawal-put-${user.id}"
        jdbc.update(
            """INSERT INTO team_attendance_photo_uploads (generation_id, session_id, team_id, uploader_membership_id,
                image_key, content_type, size_bytes, checksum_sha256, expires_at)
                VALUES (?, ?, ?, ?, ?, 'image/png', 100, 'checksum', ?)""".trimIndent(),
            generationId, sessionId, teamId, membershipId, priorPutKey, java.sql.Timestamp.from(Instant.now().plusSeconds(900)),
        )
        val first = sessions.issue(user.id, now)
        val second = sessions.issue(user.id, now)
        val staleRegistration = registrations.issue(identity, now.plusSeconds(3600))
        jdbc.update(
            "INSERT INTO oidc_mobile_handoffs (code_hash, oidc_provider, oidc_subject, oidc_email, expires_at) VALUES (?, 'KAKAO', ?, ?, ?)",
            "withdrawal-handoff-${user.id}", identity.subject, identity.email, java.sql.Timestamp.from(now.plusSeconds(3600)),
        )

        `when`("계정을 탈퇴하면") {
            withdrawal.withdraw(UserId(user.id), now.plusSeconds(1))

            then("두 세션을 모두 폐기하고 개인정보를 비식별화하며 새 가입을 허용한다") {
                authentication.authenticate(first.accessToken, now.plusSeconds(2)) shouldBe null
                authentication.authenticate(second.accessToken, now.plusSeconds(2)) shouldBe null
                users.find(identity.provider, identity.subject) shouldBe null
                shouldThrow<RegistrationTokenInvalidException> { registrations.consume(staleRegistration.token, now.plusSeconds(2)) }
                jdbc.queryForObject("SELECT COUNT(*) FROM oidc_mobile_handoffs WHERE oidc_subject = ?", Long::class.java, identity.subject) shouldBe 0L
                jdbc.queryForObject("SELECT deleted_at IS NOT NULL AND name IS NULL AND phone_number IS NULL AND oidc_subject IS NULL AND oidc_email IS NULL FROM users WHERE id = ?", Boolean::class.java, user.id) shouldBe true
                retainedHistory.find(UserId(user.id), 0, 20).map { it.reason }.toSet() shouldBe setOf("보존할 심사 사유", "보존할 사진 판단 사유")
                jdbc.queryForObject("SELECT status FROM memberships WHERE user_id = ?", String::class.java, user.id) shouldBe "WITHDRAWN"
                jdbc.queryForObject("SELECT applied_name IS NULL AND applied_phone_number IS NULL FROM membership_applications WHERE user_id = ?", Boolean::class.java, user.id) shouldBe true
                jdbc.queryForObject("SELECT name IS NULL AND phone_number IS NULL FROM generation_roster_entries WHERE id = ?", Boolean::class.java, rosterId) shouldBe true
                jdbc.queryForObject("SELECT name = '과거 명단 이름' AND phone_number = '+821099990378' FROM generation_roster_entries WHERE id = ?", Boolean::class.java, unrelatedRosterId) shouldBe true
                jdbc.queryForObject("SELECT name = '다른 사용자' AND phone_number = '+821099990478' FROM users WHERE id = ?", Boolean::class.java, other.id) shouldBe true
                jdbc.queryForObject("SELECT applied_name = '다른 신청자' AND applied_phone_number = '+821099990478' FROM membership_applications WHERE user_id = ?", Boolean::class.java, other.id) shouldBe true
                jdbc.queryForObject("SELECT name_at_publish IS NULL FROM post_recipients WHERE post_id = ? AND user_id = ?", Boolean::class.java, postId, user.id) shouldBe true
                jdbc.queryForObject("SELECT user_name IS NULL FROM team_attendance_photo_members WHERE photo_id = ? AND membership_id = ?", Boolean::class.java, photoId, membershipId) shouldBe true
                jdbc.queryForObject("SELECT image_key = ? AND object_version_id = 'version-1' AND decision_reason = '보존할 사진 판단 사유' FROM team_attendance_photos WHERE id = ?", Boolean::class.java, "withdrawal-photo-${user.id}", photoId) shouldBe true
                val priorPut = TeamPhotoSubmitCommand(sessionId, UserId(user.id), priorPutKey, setOf(membershipId))
                shouldThrow<TeamPhotoUnavailableException> { photos.uploadFor(priorPut) }
                shouldThrow<TeamPhotoNotEligibleException> {
                    photos.submit(priorPut, TeamPhotoInspect("image/png", 100, "checksum", "version-2", Instant.now()))
                }
                val rejoined = users.create("재가입 검증", "+821099990078", identity)
                createdIds += rejoined.id
                (rejoined.id != user.id) shouldBe true
            }
        }
    }

    given("세션 갱신과 계정 탈퇴가 동시에 시작되면") {
        val raceIdentity = OidcIdentity(OidcProvider.KAKAO, "withdrawal-renew-race", null)
        val raceUser = users.create("경합 사용자", "+821099990578", raceIdentity)
        createdIds += raceUser.id
        val initial = sessions.issue(raceUser.id, now)

        `when`("두 요청을 같은 시작 신호로 실행하면") {
            val executor = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val renewal = executor.submit<kotlin.Result<backend.yappplus.auth.application.SessionTokens>> {
                    start.await()
                    runCatching { sessions.renew(initial.refreshToken, now.plusSeconds(1)) }
                }
                val deletion = executor.submit {
                    start.await()
                    withdrawal.withdraw(UserId(raceUser.id), now.plusSeconds(2))
                }
                start.countDown()
                val renewed = renewal.get(15, TimeUnit.SECONDS)
                deletion.get(15, TimeUnit.SECONDS)

                then("탈퇴 완료 뒤에는 경합 중 발급된 세션도 모두 폐기한다") {
                    renewed.exceptionOrNull()?.let { (it is SessionInvalidException) shouldBe true }
                    jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, raceUser.id) shouldBe 0L
                    authentication.authenticate(initial.accessToken, now.plusSeconds(3)) shouldBe null
                    renewed.getOrNull()?.let { authentication.authenticate(it.accessToken, now.plusSeconds(3)) shouldBe null }
                }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("세션 발급과 계정 탈퇴가 동시에 시작되면") {
        val raceUser = users.create("발급 경합 사용자", "+821099990778", OidcIdentity(OidcProvider.KAKAO, "withdrawal-issue-race", null))
        createdIds += raceUser.id

        `when`("두 요청을 같은 시작 신호로 실행하면") {
            val executor = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val issue = executor.submit<kotlin.Result<backend.yappplus.auth.application.SessionTokens>> {
                    start.await()
                    runCatching { sessions.issue(raceUser.id, now.plusSeconds(1)) }
                }
                val deletion = executor.submit {
                    start.await()
                    withdrawal.withdraw(UserId(raceUser.id), now.plusSeconds(2))
                }
                start.countDown()
                val issued = issue.get(15, TimeUnit.SECONDS)
                deletion.get(15, TimeUnit.SECONDS)

                then("탈퇴 커밋 뒤에는 경합 중 발급된 세션도 유효하지 않다") {
                    issued.exceptionOrNull()?.let { (it is SessionInvalidException) shouldBe true }
                    jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, raceUser.id) shouldBe 0L
                    issued.getOrNull()?.let { authentication.authenticate(it.accessToken, now.plusSeconds(3)) shouldBe null }
                }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("OIDC 로그인 판정과 계정 탈퇴가 동시에 시작되면") {
        val raceIdentity = OidcIdentity(OidcProvider.KAKAO, "withdrawal-login-race", null)
        val raceUser = users.create("로그인 경합 사용자", "+821099990678", raceIdentity)
        createdIds += raceUser.id

        `when`("두 요청을 같은 시작 신호로 실행하면") {
            val executor = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val login = executor.submit<AuthenticationResult> {
                    start.await()
                    decision.authenticate(raceIdentity, now.plusSeconds(1), 600)
                }
                val deletion = executor.submit {
                    start.await()
                    withdrawal.withdraw(UserId(raceUser.id), now.plusSeconds(2))
                }
                start.countDown()
                val loginResult = login.get(15, TimeUnit.SECONDS)
                deletion.get(15, TimeUnit.SECONDS)

                then("이전 계정의 세션은 남지 않고 후행 로그인은 새 가입으로 처리한다") {
                    when (loginResult) {
                        is AuthenticationResult.SignedIn -> loginResult.user.id shouldBe raceUser.id
                        is AuthenticationResult.SignupRequired -> loginResult.grant.identity shouldBe raceIdentity
                    }
                    users.find(raceIdentity.provider, raceIdentity.subject) shouldBe null
                    jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, raceUser.id) shouldBe 0L
                }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    given("공지 상세 조회가 사용자 잠금을 유지하는 동안 탈퇴가 시작되면") {
        val raceUser = users.create("조회 경합 사용자", "+821099990878", OidcIdentity(OidcProvider.KAKAO, "withdrawal-post-race", null))
        createdIds += raceUser.id

        `when`("조회 트랜잭션 안에서 URL 발급을 완료할 때까지 탈퇴를 기다리게 하면") {
            val executor = Executors.newFixedThreadPool(2)
            val readStarted = CountDownLatch(1)
            val finishRead = CountDownLatch(1)
            try {
                val read = executor.submit<String> {
                    postAccess.withActiveUser(raceUser.id) {
                        readStarted.countDown()
                        finishRead.await(15, TimeUnit.SECONDS)
                        "발급된 URL"
                    }
                }
                readStarted.await(15, TimeUnit.SECONDS) shouldBe true
                val withdrawalStarted = CountDownLatch(1)
                val deletion = executor.submit {
                    withdrawalStarted.countDown()
                    withdrawal.withdraw(UserId(raceUser.id), now.plusSeconds(2))
                }
                withdrawalStarted.await(15, TimeUnit.SECONDS) shouldBe true

                then("조회가 끝나기 전 탈퇴는 커밋되지 않고 그 뒤 새 조회는 차단된다") {
                    try {
                        deletion.isDone shouldBe false
                    } finally {
                        finishRead.countDown()
                    }
                    read.get(15, TimeUnit.SECONDS) shouldBe "발급된 URL"
                    deletion.get(15, TimeUnit.SECONDS)
                    shouldThrow<UserPostNotFoundException> { postAccess.withActiveUser(raceUser.id) { "새 URL" } }
                }
            } finally {
                finishRead.countDown()
                executor.shutdownNow()
            }
        }
    }

    given("거절된 Member만 있고 Membership이 없는 계정") {
        val rejectedUser = users.create("거절 후 탈퇴", "+821099990978", OidcIdentity(OidcProvider.KAKAO, "withdrawal-rejected-zero", null))
        createdIds += rejectedUser.id
        val reviewerId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "withdrawal-rejected-reviewer-${rejectedUser.id}",
        )!!
        staffIds += reviewerId
        jdbc.update("UPDATE members SET review_status = 'REJECTED', review_source = 'STAFF', reviewed_by_staff_id = ?, reviewed_at = ?, rejection_reason = '보존할 거절 사유' WHERE user_id = ?",
            reviewerId, java.sql.Timestamp.from(now), rejectedUser.id)

        `when`("계정을 탈퇴하면") {
            withdrawal.withdraw(UserId(rejectedUser.id), now.plusSeconds(4))
            then("Membership이 없어도 삭제되고 거절 심사 상태와 사유는 보존된다") {
                jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean::class.java, rejectedUser.id) shouldBe true
                jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE user_id = ?", Long::class.java, rejectedUser.id) shouldBe 0L
                jdbc.queryForObject("SELECT review_status = 'REJECTED' AND rejection_reason = '보존할 거절 사유' FROM members WHERE user_id = ?", Boolean::class.java, rejectedUser.id) shouldBe true
            }
        }
    }

    given("이미 탈퇴한 기수와 활동 중인 기수가 함께 있는 계정") {
        val multiUser = users.create("여러 기수 탈퇴", "+821099991078", OidcIdentity(OidcProvider.KAKAO, "withdrawal-multiple-generations", null))
        createdIds += multiUser.id
        val oldGeneration = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '과거 탈퇴 기수', '2028-01-01', '2028-12-31') RETURNING id",
            Long::class.java, multiUser.id + 400000,
        )!!
        val activeGeneration = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '현재 활동 기수', '2029-01-01', '2029-12-31') RETURNING id",
            Long::class.java, multiUser.id + 500000,
        )!!
        generationIds += listOf(oldGeneration, activeGeneration)
        val oldMembership = jdbc.queryForObject(
            "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at, withdrawn_at) VALUES (?, ?, 'PLAYER', 'WITHDRAWN', ?, ?, ?) RETURNING id",
            Long::class.java, multiUser.id, oldGeneration, java.sql.Timestamp.from(now.minusSeconds(200)),
            java.sql.Timestamp.from(now.minusSeconds(100)), java.sql.Timestamp.from(now.minusSeconds(100)),
        )!!
        val activeMembership = jdbc.queryForObject(
            "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'OB', 'OB', ?, ?) RETURNING id",
            Long::class.java, multiUser.id, activeGeneration, java.sql.Timestamp.from(now.minusSeconds(200)), java.sql.Timestamp.from(now.minusSeconds(200)),
        )!!

        `when`("계정을 탈퇴하면") {
            withdrawal.withdraw(UserId(multiUser.id), now.plusSeconds(5))
            then("이미 탈퇴한 이력은 중복하지 않고 활동 중인 기수만 새로 전이한다") {
                jdbc.queryForObject("SELECT status FROM memberships WHERE id = ?", String::class.java, oldMembership) shouldBe "WITHDRAWN"
                jdbc.queryForObject("SELECT status FROM memberships WHERE id = ?", String::class.java, activeMembership) shouldBe "WITHDRAWN"
                jdbc.queryForObject("SELECT COUNT(*) FROM membership_status_histories WHERE membership_id = ?", Long::class.java, oldMembership) shouldBe 0L
                jdbc.queryForObject("SELECT COUNT(*) FROM membership_status_histories WHERE membership_id = ? AND changed_status = 'WITHDRAWN'", Long::class.java, activeMembership) shouldBe 1L
            }
        }
    }
})
