package backend.yappplus.member

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import backend.yappplus.user.OidcProvider
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AppStaffMembershipAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val registrations: RegistrationTokenPort,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    var generationId = 0L
    var staffId = 0L
    var staffToken = ""
    var sequence = 0
    fun pending(): Triple<Long, Long, String> {
        val n = ++sequence
        val user = users.create("앱 운영회원$n", "+82109933000$n", OidcIdentity(OidcProvider.KAKAO, "app-staff-$n", null))
        val member = jdbc.queryForObject("SELECT id FROM members WHERE user_id=?", Long::class.java, user.id)!!
        return Triple(user.id, member, sessions.issue(user.id, Instant.now()).accessToken)
    }
    fun approve(memberId: Long, kind: String = "MANUAL", rosterId: Long? = null) = mvc.perform(
        post("/api/admin/membership-approvals/$memberId/approve")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken").contentType("application/json")
            .content("""{"approvalType":"$kind","role":"STAFF","generationId":$generationId,"position":"SERVER","rosterEntryId":$rosterId}"""),
    )
    beforeSpec {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        generationId = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES(99331,'앱 STAFF 기수',?,?) RETURNING id", Long::class.java, today, today)!!
        staffId = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES('app-staff-operator','$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java)!!
        staffToken = staffAuth.login(StaffLoginCommand("app-staff-operator", "test-password")).accessToken
    }
    afterSpec {
        val memberIds = "SELECT id FROM members WHERE user_id IN (SELECT id FROM users WHERE oidc_subject LIKE 'app-staff-%')"
        val membershipIds = "SELECT id FROM memberships WHERE generation_id=$generationId"
        jdbc.update("DELETE FROM membership_admin_changes WHERE membership_id IN ($membershipIds)")
        jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN ($membershipIds)")
        jdbc.update("DELETE FROM attendance_records WHERE membership_id IN ($membershipIds)")
        jdbc.update("DELETE FROM sessions WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM memberships WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM member_review_histories WHERE member_id IN ($memberIds)")
        jdbc.update("DELETE FROM generation_roster_registration_rows WHERE registration_id IN (SELECT id FROM generation_roster_registrations WHERE generation_id=?)", generationId)
        jdbc.update("DELETE FROM generation_roster_registrations WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM generation_roster_entries WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM members WHERE id IN ($memberIds)")
        jdbc.update("DELETE FROM auth_sessions WHERE user_id IN (SELECT id FROM users WHERE oidc_subject LIKE 'app-staff-%')")
        jdbc.update("DELETE FROM users WHERE oidc_subject LIKE 'app-staff-%'")
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'app-staff-%'")
        jdbc.update("DELETE FROM teams WHERE generation_id=?", generationId)
        jdbc.update("DELETE FROM generations WHERE id=?", generationId)
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staffId)
        jdbc.update("DELETE FROM staff WHERE id=?", staffId)
    }
    given("신규 앱 사용자의 STAFF 수동 승인") {
        then("STAFF 최초 역할과 프로필을 표시하고 관리자 권한과 PLAYER 점수 권한은 부여하지 않는다") {
            val staffAccountsBefore = jdbc.queryForObject("SELECT count(*) FROM staff", Int::class.java)
            val (userId, memberId, token) = pending()
            approve(memberId).andExpect(status().isOk).andExpect(jsonPath("$.role").value("STAFF"))
                .andExpect(jsonPath("$.memberships[0].joinedAs").value("STAFF"))
                .andExpect(jsonPath("$.memberships[0].status").value("STAFF"))
            mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.membershipStatus").value("STAFF"))
                .andExpect(jsonPath("$.generationId").value(generationId)).andExpect(jsonPath("$.position").value("SERVER"))
            mvc.perform(get("/api/admin/generations/$generationId/members").header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].status").value("STAFF"))
            mvc.perform(get("/api/admin/generations/$generationId/members/$memberId").header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken"))
                .andExpect(status().isOk).andExpect(jsonPath("$.attendanceScore").value(org.hamcrest.Matchers.nullValue()))
            mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isForbidden)
            mvc.perform(get("/api/admin/generations").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            jdbc.queryForObject("SELECT count(*) FROM staff", Int::class.java) shouldBe staffAccountsBefore
            jdbc.queryForObject("SELECT joined_as FROM memberships WHERE user_id=?", String::class.java, userId) shouldBe "STAFF"
        }
    }
    given("STAFF 명단과 일치하는 가입 요청") {
        then("명단 저장과 자동 승인 및 수동 명단 승인에서 STAFF 상태와 감사 스냅샷을 유지한다") {
            val (_, manualMemberId, _) = pending()
            val manualName = "앱 운영회원$sequence"
            val manualPhone = "010-9933-000$sequence"
            mvc.perform(post("/api/admin/generations/$generationId/roster-registrations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken").contentType("application/json")
                .content("""{"generationId":$generationId,"entries":[{"clientRowId":"auto","generationId":$generationId,"name":"자동 STAFF","phoneNumber":"010-9933-0010","position":"SERVER","role":"STAFF"},{"clientRowId":"manual","generationId":$generationId,"name":"$manualName","phoneNumber":"$manualPhone","position":"PM","role":"STAFF"}]}"""))
                .andExpect(status().isCreated)
            val registration = registrations.issue(OidcIdentity(OidcProvider.KAKAO, "app-staff-auto", null), Instant.now().plusSeconds(600))
            mvc.perform(post("/api/users").contentType("application/json").content("""{"registrationToken":"${registration.token}","name":"자동 STAFF","phoneNumber":"+821099330010"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.result").value("SIGNED_IN"))
            jdbc.queryForObject("SELECT ms.joined_as||':'||ms.status FROM memberships ms JOIN users u ON u.id=ms.user_id WHERE u.oidc_subject='app-staff-auto'", String::class.java) shouldBe "STAFF:STAFF"
            jdbc.queryForObject("SELECT h.role||':'||h.selected_membership_status FROM member_review_histories h JOIN members m ON m.id=h.member_id JOIN users u ON u.id=m.user_id WHERE u.oidc_subject='app-staff-auto'", String::class.java) shouldBe "STAFF:STAFF"
            val rosterId = jdbc.queryForObject("SELECT r.id FROM generation_roster_entries r JOIN users u ON u.phone_number=r.phone_number JOIN members m ON m.user_id=u.id WHERE r.generation_id=? AND m.id=?", Long::class.java, generationId, manualMemberId)!!
            approve(manualMemberId, "ROSTER", rosterId).andExpect(status().isOk).andExpect(jsonPath("$.memberships[0].status").value("STAFF"))
            jdbc.queryForObject("SELECT status FROM generation_roster_entries WHERE id=?", String::class.java, rosterId) shouldBe "MATCHED"
        }
    }
    given("최초 STAFF 소속의 과거 마감 세션과 운영진 정정") {
        then("STAFF 기간에 PLAYER 이력을 만들지 않고 PLAYER 복귀와 STAFF 재정정에서 팀·최초 역할을 보존한다") {
            val (userId, memberId, _) = pending()
            approve(memberId).andExpect(status().isOk)
            val membershipId = jdbc.queryForObject("SELECT id FROM memberships WHERE user_id=?", Long::class.java, userId)!!
            val teamId = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES(?,'STAFF 팀') RETURNING id", Long::class.java, generationId)!!
            jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", teamId, membershipId)
            jdbc.update("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,attendance_closed_at) VALUES(?,'과거 세션','TEAM',CURRENT_TIMESTAMP-INTERVAL '2 hours',CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP-INTERVAL '30 minutes')", generationId)
            fun correct(status: String, revision: Long) = mvc.perform(put("/api/admin/generations/$generationId/members/$memberId")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $staffToken").contentType("application/json")
                .content("""{"position":"SERVER","status":"$status","expectedRevision":$revision}"""))
            correct("PLAYER", 0).andExpect(status().isOk).andExpect(jsonPath("$.attendanceScore").value(100))
            correct("STAFF", 1).andExpect(status().isOk).andExpect(jsonPath("$.status").value("STAFF"))
                .andExpect(jsonPath("$.teamName").value("STAFF 팀"))
            jdbc.queryForObject("SELECT joined_as FROM memberships WHERE id=?", String::class.java, membershipId) shouldBe "STAFF"
            jdbc.queryForObject("SELECT team_id FROM memberships WHERE id=?", Long::class.java, membershipId) shouldBe teamId
            jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE membership_id=?", Int::class.java, membershipId) shouldBe 0
        }
    }
})
