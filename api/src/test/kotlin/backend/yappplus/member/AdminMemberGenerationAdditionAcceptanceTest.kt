package backend.yappplus.member

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.SessionPort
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
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminMemberGenerationAdditionAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val sessions: SessionPort,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    var source = 0L
    var target = 0L
    var future = 0L
    var actor = 0L
    var team = 0L
    var token = ""
    var sequence = 0
    fun fixture(status: String = "OB"): GenerationAdditionFixture {
        val n = ++sequence
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES('기수 추가 회원',?,'KAKAO',?) RETURNING id", Long::class.java, "+82109944000$n", "generation-add-$n")!!
        val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES(?,'APPROVED','STAFF',?,?,CURRENT_TIMESTAMP) RETURNING id", Long::class.java, user, status, actor)!!
        val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,team_id,joined_at,status_changed_at,admin_revision) VALUES(?,?,?,?,?,'WEB',?,TIMESTAMPTZ '2020-01-01Z',TIMESTAMPTZ '2020-01-01Z',7) RETURNING id", Long::class.java, user, member, source, status, status, team)!!
        return GenerationAdditionFixture(user, member, membership)
    }
    fun update(f: GenerationAdditionFixture, extra: String = "", revision: Long = 7, generation: Long = source, status: String = "OB") = mvc.perform(
        put("/api/admin/generations/$generation/members/${f.member}")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType("application/json")
            .content("""{"position":"SERVER","status":"$status","expectedRevision":$revision$extra}"""),
    )
    beforeSpec {
        fun generation(number: Int, year: Int) = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES(?,'기수 추가 검증',?::date,?::date) RETURNING id", Long::class.java, number, "$year-01-01", "$year-12-31")!!
        source = generation(99521, 2020)
        target = generation(99522, 2021)
        future = generation(99523, 2100)
        actor = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES('generation-add-operator',crypt('test-password',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
        token = staffAuth.login(StaffLoginCommand("generation-add-operator", "test-password")).accessToken
        team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES(?,'원본 팀') RETURNING id", Long::class.java, source)!!
    }
    afterSpec {
        val users = "SELECT id FROM users WHERE oidc_subject LIKE 'generation-add-%' OR id IN (SELECT user_id FROM members WHERE id IN (SELECT member_id FROM memberships WHERE generation_id=$source))"
        val memberships = "SELECT id FROM memberships WHERE generation_id IN ($source,$target,$future)"
        jdbc.update("DELETE FROM user_admin_name_changes WHERE user_id IN ($users)")
        jdbc.update("DELETE FROM membership_admin_changes WHERE membership_id IN ($memberships)")
        jdbc.update("DELETE FROM membership_status_histories WHERE membership_id IN ($memberships)")
        jdbc.update("DELETE FROM attendance_records WHERE membership_id IN ($memberships)")
        jdbc.update("DELETE FROM sessions WHERE generation_id IN ($source,$target,$future)")
        jdbc.update("DELETE FROM member_review_histories WHERE generation_id IN ($source,$target,$future)")
        jdbc.update("DELETE FROM auth_sessions WHERE user_id IN ($users)")
        // Keep user ids before deleting memberships, including anonymized withdrawn users.
        val userIds = jdbc.queryForList("SELECT DISTINCT user_id FROM memberships WHERE generation_id=?", Long::class.java, source)
        jdbc.update("DELETE FROM memberships WHERE generation_id IN ($source,$target,$future)")
        userIds.forEach { id -> jdbc.update("DELETE FROM members WHERE user_id=?", id); jdbc.update("DELETE FROM users WHERE id=?", id) }
        jdbc.update("DELETE FROM teams WHERE generation_id IN ($source,$target,$future)")
        jdbc.update("DELETE FROM generations WHERE id IN ($source,$target,$future)")
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", actor)
        jdbc.update("DELETE FROM staff WHERE id=?", actor)
    }
    given("과거 PLAYER 점수와 팀을 가진 회원의 새 기수 활동 추가") {
        then("원본을 보존하고 과거 마감 세션을 소급 차감하지 않은 새 소속을 반환한다") {
            val f = fixture("PLAYER")
            val closed = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,attendance_closed_at) VALUES(?,'원본 마감','TEAM',TIMESTAMPTZ '2020-06-01T10:00Z',TIMESTAMPTZ '2020-06-01T13:00Z',TIMESTAMPTZ '2020-06-01T14:00Z') RETURNING id", Long::class.java, source)!!
            jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,score_delta) VALUES(?,?,?,'ABSENT',-20)", source, closed, f.membership)
            jdbc.update("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,attendance_closed_at) VALUES(?,'대상 과거 마감','TEAM',TIMESTAMPTZ '2021-06-01T10:00Z',TIMESTAMPTZ '2021-06-01T13:00Z',TIMESTAMPTZ '2021-06-01T14:00Z')", target)
            val before = jdbc.queryForObject("SELECT row_to_json(ms)::text FROM memberships ms WHERE id=?", String::class.java, f.membership)
            update(f, ",\"targetGenerationId\":$target", status = "PLAYER")
                .andExpect(status().isOk).andExpect(jsonPath("$.generationId").value(target))
                .andExpect(jsonPath("$.membershipId").value(org.hamcrest.Matchers.not(f.membership.toInt())))
                .andExpect(jsonPath("$.revision").value(0)).andExpect(jsonPath("$.attendanceScore").value(100))
                .andExpect(jsonPath("$.teamName").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.changes[0].field").value("GENERATION_ADDED"))
            jdbc.queryForObject("SELECT row_to_json(ms)::text FROM memberships ms WHERE id=?", String::class.java, f.membership) shouldBe before
            mvc.perform(get("/api/admin/generations/$source/members/${f.member}").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.attendanceScore").value(80)).andExpect(jsonPath("$.teamName").value("원본 팀"))
            mvc.perform(get("/api/admin/generations/$target/members/${f.member}").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.generationId").value(target))
            update(f, ",\"targetGenerationId\":$target", status = "PLAYER").andExpect(status().isConflict)
        }
    }
    given("대상 기수 입력과 기존 수정 계약") {
        then("없는 기수와 잘못된 Long 입력을 거절하고 생략하면 기존 소속을 수정한다") {
            val f = fixture()
            update(f, ",\"targetGenerationId\":9223372036854775807").andExpect(status().isNotFound)
            listOf("0", "-1", "1.5", "true", "\"1\"", "9223372036854775808").forEach { raw ->
                update(f, ",\"targetGenerationId\":$raw").andExpect(status().isBadRequest)
            }
            update(f).andExpect(status().isOk).andExpect(jsonPath("$.generationId").value(source))
                .andExpect(jsonPath("$.membershipId").value(f.membership)).andExpect(jsonPath("$.revision").value(8))
            update(f, ",\"targetGenerationId\":null", revision = 8).andExpect(status().isOk).andExpect(jsonPath("$.revision").value(8))
            update(f, ",\"targetGenerationId\":$source", revision = 8).andExpect(status().isOk).andExpect(jsonPath("$.revision").value(8))
            mvc.perform(put("/api/admin/generations/$source/members/${f.member}").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized)
        }
    }
    given("전역 이름 정정과 기수 추가를 함께 요청하는 회원") {
        then("모든 기수와 프로필에 이름·공유 감사를 반영하고 탈퇴 시 감사 이름을 비식별화한다") {
            val f = fixture()
            jdbc.update("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at,admin_revision) VALUES(?,?,?,'OB','OB',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,7)", f.user, f.member, target)
            val longName = " " + "가".repeat(98) + " "
            update(f, ",\"name\":\"$longName\"").andExpect(status().isOk)
                .andExpect(jsonPath("$.name").value(longName)).andExpect(jsonPath("$.revision").value(8))
            mvc.perform(get("/api/admin/generations/$target/members/${f.member}").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.name").value(longName))
                .andExpect(jsonPath("$.revision").value(8)).andExpect(jsonPath("$.changes[0].field").value("NAME"))
            update(f, revision = 7, generation = target).andExpect(status().isConflict)
            update(f, ",\"name\":\"$longName\"", revision = 8).andExpect(status().isOk).andExpect(jsonPath("$.revision").value(8))
            jdbc.queryForObject("SELECT count(*) FROM user_admin_name_changes WHERE user_id=?", Int::class.java, f.user) shouldBe 1
            update(f, ",\"name\":\"기수 공통 이름\",\"targetGenerationId\":$future", revision = 8, status = "STAFF")
                .andExpect(status().isOk).andExpect(jsonPath("$.generationId").value(future))
                .andExpect(jsonPath("$.revision").value(0)).andExpect(jsonPath("$.status").value("STAFF"))
            val userToken = sessions.issue(f.user, Instant.now()).accessToken
            mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $userToken"))
                .andExpect(status().isOk).andExpect(jsonPath("$.name").value("기수 공통 이름"))
            mvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $userToken"))
                .andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT count(*) FROM user_admin_name_changes WHERE user_id=? AND before_name IS NULL AND after_name IS NULL AND anonymized_at IS NOT NULL", Int::class.java, f.user) shouldBe 2
            jdbc.queryForObject("SELECT count(*) FROM user_admin_name_changes WHERE user_id=? AND changed_by_staff_id=? AND changed_at IS NOT NULL", Int::class.java, f.user, actor) shouldBe 2
        }
    }
    given("선택적인 이름 필드의 잘못된 값") {
        then("명시 null·비문자열·공백·100자 초과를 거절하고 이름을 유지한다") {
            val f = fixture()
            listOf("null", "3", "true", "[]", "{}", "\"\"", "\" \"", "\"${"가".repeat(101)}\"", "\"\\u0000\"", "\"\\uD800\"", "\"\\uDC00\"").forEach { raw ->
                update(f, ",\"name\":$raw").andExpect(status().isBadRequest)
            }
            jdbc.queryForObject("SELECT name FROM users WHERE id=?", String::class.java, f.user) shouldBe "기수 추가 회원"
            update(f, ",\"name\":\"정상\\uD83D\\uDE00\"").andExpect(status().isOk)
                .andExpect(jsonPath("$.name").value("정상😀"))
        }
    }
})

private data class GenerationAdditionFixture(val user: Long, val member: Long, val membership: Long)
