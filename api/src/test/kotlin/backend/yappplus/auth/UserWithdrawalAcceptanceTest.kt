package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.attendance.application.TeamPhotoUploadUrl
import backend.yappplus.member.application.ApproveMemberCommand
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalType
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberRole
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserWithdrawalPort
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.Base64

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, WithdrawalPhotoStorageTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserWithdrawalAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val registrations: RegistrationTokenPort,
    private val authentication: AccessTokenAuthenticationPort,
    private val withdrawal: UserWithdrawalPort,
    private val approval: MemberApprovalPort,
    private val photoStorage: RecordingWithdrawalPhotoStorage,
    private val staffAuthentication: StaffAuthenticationService,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val ids = mutableListOf<Long>()
    val staffIds = mutableListOf<Long>()
    val generationIds = mutableListOf<Long>()
    val teamIds = mutableListOf<Long>()
    val sessionIds = mutableListOf<Long>()
    afterSpec {
        ids.forEach { id ->
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", id)
            jdbc.update("DELETE FROM team_attendance_photo_members WHERE membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM team_attendance_photos WHERE uploader_membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE uploader_membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN (SELECT id FROM memberships WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM memberships WHERE user_id = ?", id)
            jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id = ?)", id)
            jdbc.update("DELETE FROM members WHERE user_id = ?", id)
            jdbc.update("DELETE FROM users WHERE id = ?", id)
        }
        sessionIds.forEach { jdbc.update("DELETE FROM sessions WHERE id = ?", it) }
        teamIds.forEach { jdbc.update("DELETE FROM teams WHERE id = ?", it) }
        generationIds.forEach { jdbc.update("DELETE FROM generation_roster_entries WHERE generation_id = ?", it) }
        generationIds.forEach { jdbc.update("DELETE FROM generations WHERE id = ?", it) }
        staffIds.forEach { id ->
            jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", id)
            jdbc.update("DELETE FROM staff WHERE id = ?", id)
        }
    }

    given("서로 다른 두 세션이 있는 심사 대기 계정") {
        val user = users.create("HTTP 탈퇴 검증", "+821099990079", OidcIdentity(OidcProvider.KAKAO, "withdrawal-http-subject", null))
        jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=CURRENT_TIMESTAMP WHERE user_id=?", user.id)
        ids += user.id
        val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, user.id)!!
        val staffLoginId = "withdrawal-staff-${user.id}"
        val staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, staffLoginId,
        )!!
        staffIds += staffId
        jdbc.update("INSERT INTO member_review_histories (member_id, event_type, review_source, reviewed_by_staff_id, rejection_reason) VALUES (?, 'REJECTED', 'STAFF', ?, 'Staff 보존 사유')", memberId, staffId)
        val staffToken = staffAuthentication.login(StaffLoginCommand(staffLoginId, "test-password")).accessToken
        val first = sessions.issue(user.id, Instant.now())
        val second = sessions.issue(user.id, Instant.now())
        val logoutOnly = sessions.issue(user.id, Instant.now())
        val generationId = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '사진 HTTP 검증 기수', '2026-01-01', '2026-12-31') RETURNING id",
            Long::class.java, user.id + 300000,
        )!!
        generationIds += generationId
        val teamId = jdbc.queryForObject("INSERT INTO teams (generation_id, name) VALUES (?, '사진 HTTP 검증 팀') RETURNING id", Long::class.java, generationId)!!
        teamIds += teamId
        val sessionId = jdbc.queryForObject(
            "INSERT INTO sessions (generation_id, name, session_type, starts_at, ends_at) VALUES (?, '사진 HTTP 검증 모임', 'TEAM', ?, ?) RETURNING id",
            Long::class.java, generationId, java.sql.Timestamp.from(Instant.now().minusSeconds(60)), java.sql.Timestamp.from(Instant.now().plusSeconds(3600)),
        )!!
        sessionIds += sessionId
        val membershipId = jdbc.queryForObject(
            "INSERT INTO memberships (user_id, generation_id, joined_as, status, team_id, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', ?, now(), now()) RETURNING id",
            Long::class.java, user.id, generationId, teamId,
        )!!
        val imageKey = "withdrawal-http-photo-${user.id}"
        val uploadId = jdbc.queryForObject(
            """INSERT INTO team_attendance_photo_uploads (generation_id, session_id, team_id, uploader_membership_id,
                image_key, content_type, size_bytes, checksum_sha256, expires_at)
                VALUES (?, ?, ?, ?, ?, 'image/png', 100, 'checksum', ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, sessionId, teamId, membershipId, imageKey, java.sql.Timestamp.from(Instant.now().plusSeconds(300)),
        )!!
        val photoId = jdbc.queryForObject(
            """INSERT INTO team_attendance_photos (upload_id, generation_id, session_id, team_id, uploader_membership_id,
                image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at, status)
                VALUES (?, ?, ?, ?, ?, ?, 'version-1', 'image/png', 100, 'checksum', ?, ?, 'REJECTED') RETURNING id""".trimIndent(),
            Long::class.java, uploadId, generationId, sessionId, teamId, membershipId, imageKey,
            java.sql.Timestamp.from(Instant.now()), java.sql.Timestamp.from(Instant.now()),
        )!!
        jdbc.update("INSERT INTO team_attendance_photo_members (photo_id, membership_id, user_name, selected) VALUES (?, ?, '사진 복제 이름', true)", photoId, membershipId)

        then("현재 세션 로그아웃은 반복해도 204이며 다른 세션은 유지한다") {
            repeat(2) {
                mockMvc.perform(delete("/api/auth/sessions/current")
                    .contentType("application/json")
                    .content("{\"refreshToken\":\"${logoutOnly.refreshToken}\"}"))
                    .andExpect(status().isNoContent)
            }
            authentication.authenticate(logoutOnly.accessToken, Instant.now()) shouldBe null
            authentication.authenticate(first.accessToken, Instant.now()) shouldBe backend.yappplus.user.UserId(user.id)
            authentication.authenticate(second.accessToken, Instant.now()) shouldBe backend.yappplus.user.UserId(user.id)
        }

        `when`("첫 세션으로 통합 탈퇴를 요청하면") {
            then("204를 반환하고 두 세션의 다음 요청을 모두 401로 거절한다") {
                val executor = Executors.newFixedThreadPool(2)
                val putEntered = CountDownLatch(1)
                val putRelease = CountDownLatch(1)
                photoStorage.putEntered = putEntered
                photoStorage.putRelease = putRelease
                try {
                    val checksum = Base64.getEncoder().encodeToString(ByteArray(32))
                    val presign = executor.submit<MvcResult> {
                        mockMvc.perform(post("/api/sessions/$sessionId/team-attendance-photos/presign")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer ${first.accessToken}")
                            .contentType("application/json")
                            .content("""{"filename":"team.png","contentType":"image/png","sizeBytes":100,"checksumSha256":"$checksum"}"""))
                            .andReturn()
                    }
                    putEntered.await(15, TimeUnit.SECONDS) shouldBe true
                    val deletionStarted = CountDownLatch(1)
                    val deletion = executor.submit<MvcResult> {
                        deletionStarted.countDown()
                        mockMvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${first.accessToken}"))
                            .andReturn()
                    }
                    deletionStarted.await(15, TimeUnit.SECONDS) shouldBe true
                    deletion.isDone shouldBe false
                    putRelease.countDown()
                    presign.get(15, TimeUnit.SECONDS).response.status shouldBe 200
                    deletion.get(15, TimeUnit.SECONDS).response.status shouldBe 204
                } finally {
                    putRelease.countDown()
                    photoStorage.putEntered = null
                    photoStorage.putRelease = null
                    executor.shutdownNow()
                }
                listOf(first, second).forEach { session ->
                    mockMvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${session.accessToken}"))
                        .andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                }
                jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean::class.java, user.id) shouldBe true
                jdbc.queryForObject("SELECT status = 'WITHDRAWN' AND team_id = ? FROM memberships WHERE id = ?", Boolean::class.java, teamId, membershipId) shouldBe true
                mockMvc.perform(get("/api/admin/users/${user.id}/retained-history")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].reason").value("Staff 보존 사유"))
                    .andExpect(jsonPath("$.items[0].sourceType").value("MEMBER_REVIEW"))
                mockMvc.perform(get("/api/admin/users/${user.id}/retained-history"))
                    .andExpect(status().isUnauthorized)
                val staffPhotoPath = "/api/admin/generations/$generationId/sessions/$sessionId/team-attendance-photos"
                mockMvc.perform(get(staffPhotoPath).header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].readUrl").value("https://photo.example.test/$imageKey"))
                    .andExpect(jsonPath("$.items[0].uploaderName").value(null))
                    .andExpect(jsonPath("$.items[0].members[0].userName").value(null))
                mockMvc.perform(get(staffPhotoPath)).andExpect(status().isUnauthorized)
                mockMvc.perform(get(staffPhotoPath).header(HttpHeaders.AUTHORIZATION, "Bearer ${second.accessToken}"))
                    .andExpect(status().isUnauthorized)
                val rejoinToken = registrations.issue(OidcIdentity(OidcProvider.KAKAO, "withdrawal-http-subject", null), Instant.now().plusSeconds(600)).token
                mockMvc.perform(post("/api/users")
                    .contentType("application/json")
                    .content("""{"registrationToken":"$rejoinToken","name":"재가입 수동 승인","phoneNumber":"+821099990079"}"""))
                    .andExpect(status().isOk)
                val rejoinedId = jdbc.queryForObject("SELECT id FROM users WHERE oidc_provider = 'KAKAO' AND oidc_subject = 'withdrawal-http-subject' AND deleted_at IS NULL", Long::class.java)!!
                ids += rejoinedId
                val manualMemberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, rejoinedId)!!
                jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE user_id = ?", Long::class.java, rejoinedId) shouldBe 0L
                mockMvc.perform(post("/api/admin/membership-approvals/$manualMemberId/approve")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken")
                    .contentType("application/json")
                    .content("""{"approvalType":"MANUAL","role":"PLAYER","generationId":$generationId}"""))
                    .andExpect(status().isOk)
                jdbc.queryForObject("SELECT status FROM memberships WHERE user_id = ? AND generation_id = ?", String::class.java, rejoinedId, generationId) shouldBe "PLAYER"

                val rosterUser = users.create("재가입 명단 승인", "+821099991179", OidcIdentity(OidcProvider.APPLE, "withdrawal-roster-rejoin", null))
                ids += rosterUser.id
                val rosterMemberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, rosterUser.id)!!
                val rosterId = jdbc.queryForObject(
                    "INSERT INTO generation_roster_entries (generation_id, name, phone_number, registered_by_staff_id) VALUES (?, '재가입 명단 승인', '+821099991179', ?) RETURNING id",
                    Long::class.java, generationId, staffId,
                )!!
                mockMvc.perform(get("/api/admin/membership-approvals/$rosterMemberId/roster-candidates?generationId=$generationId")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$[0].rosterEntryId").value(rosterId))
                mockMvc.perform(post("/api/admin/membership-approvals/$rosterMemberId/approve")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken")
                    .contentType("application/json")
                    .content("""{"approvalType":"ROSTER","role":"PLAYER","rosterEntryId":$rosterId}"""))
                    .andExpect(status().isOk)
                jdbc.queryForObject("SELECT status FROM memberships WHERE user_id = ? AND generation_id = ?", String::class.java, rosterUser.id, generationId) shouldBe "PLAYER"
                mockMvc.perform(get("/api/admin/users/9223372036854775807/retained-history")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"))
            }
        }
    }

    listOf("승인", "거절").forEach { reviewType ->
        given("심사 $reviewType 요청과 계정 탈퇴가 동시에 시작되면") {
            val user = users.create(
                "심사 경합 사용자", if (reviewType == "승인") "+821099990179" else "+821099990279",
                OidcIdentity(OidcProvider.KAKAO, "withdrawal-review-${reviewType}", null),
            )
            ids += user.id
            val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id = ?", Long::class.java, user.id)!!
            val staffId = jdbc.queryForObject(
                "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
                Long::class.java, "withdrawal-review-${user.id}",
            )!!
            staffIds += staffId
            val generationId = if (reviewType == "승인") jdbc.queryForObject(
                "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '심사 경합 기수', '2027-01-01', '2027-12-31') RETURNING id",
                Long::class.java, user.id + 200000,
            )!!.also { generationIds += it } else null

            `when`("같은 시작 신호로 두 요청을 실행하면") {
                val executor = Executors.newFixedThreadPool(2)
                val start = CountDownLatch(1)
                try {
                    val review = executor.submit<kotlin.Result<Unit>> {
                        start.await()
                        runCatching {
                            if (reviewType == "승인") {
                                approval.approve(
                                    ApproveMemberCommand(MemberId(memberId), MemberApprovalType.MANUAL, MemberRole.PLAYER, null, null, generationId, null),
                                    staffId, Instant.now(),
                                )
                            } else {
                                approval.reject(RejectMemberCommand(MemberId(memberId), "심사 경합 사유"), staffId, Instant.now())
                            }
                            Unit
                        }
                    }
                    val deletion = executor.submit {
                        start.await()
                        withdrawal.withdraw(UserId(user.id), Instant.now())
                    }
                    start.countDown()
                    val reviewResult = review.get(15, TimeUnit.SECONDS)
                    deletion.get(15, TimeUnit.SECONDS)

                    then("탈퇴 커밋 뒤 활성 Membership이 남지 않고 심사 요청은 직렬화된다") {
                        reviewResult.exceptionOrNull()?.let { (it is MemberConflictException) shouldBe true }
                        jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean::class.java, user.id) shouldBe true
                        jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE user_id = ? AND status <> 'WITHDRAWN'", Long::class.java, user.id) shouldBe 0L
                    }
                } finally {
                    executor.shutdownNow()
                }
            }
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class WithdrawalPhotoStorageTestConfiguration {
    @Bean
    @Primary
    fun withdrawalPhotoStorage(): RecordingWithdrawalPhotoStorage = RecordingWithdrawalPhotoStorage()
}

internal class RecordingWithdrawalPhotoStorage : TeamPhotoStoragePort {
    @Volatile var putEntered: CountDownLatch? = null
    @Volatile var putRelease: CountDownLatch? = null

    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String {
        (ttl <= Duration.ofMinutes(5)) shouldBe true
        return "https://photo.example.test/$imageKey"
    }

    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl {
        (ttl <= Duration.ofMinutes(5)) shouldBe true
        putEntered?.countDown()
        putRelease?.await(15, TimeUnit.SECONDS)?.let { it shouldBe true }
        return TeamPhotoUploadUrl(imageKey, "https://upload.example.test/$imageKey", emptyMap(), Instant.now().plus(ttl))
    }

    override fun inspect(imageKey: String): TeamPhotoInspect = error("사용하지 않음")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("사용하지 않음")
    override fun deleteAllVersions(imageKey: String) = error("사용하지 않음")
}
