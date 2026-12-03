package backend.yappplus.user

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import com.fasterxml.jackson.databind.json.JsonMapper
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserProfileAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val mapper = JsonMapper.builder().build()
    val userIds = mutableListOf<Long>()
    val generationIds = mutableListOf<Long>()
    val sequence = AtomicInteger(9300)
    fun newUser(): Pair<Long, String> {
        val suffix = sequence.incrementAndGet()
        val user = users.create("프로필 사용자", "+8210${suffix}0000",
            OidcIdentity(OidcProvider.KAKAO, "profile-http-$suffix", null))
        userIds += user.id
        return user.id to sessions.issue(user.id, Instant.now()).accessToken
    }
    afterSpec {
        userIds.forEach { id ->
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", id)
            jdbc.update("DELETE FROM memberships WHERE user_id = ?", id)
            jdbc.update("DELETE FROM members WHERE user_id = ?", id)
            jdbc.update("DELETE FROM users WHERE id = ?", id)
        }
        generationIds.forEach {
            jdbc.update("DELETE FROM teams WHERE generation_id = ?", it)
            jdbc.update("DELETE FROM generations WHERE id = ?", it)
        }
    }

    given("Bearer access token을 가진 사용자") {
        `when`("가입 심사 대기로 소속이 없으면") {
            then("본인 ID와 이름, 명시적 null 네 필드를 200으로 반환한다") {
                val (userId, token) = newUser()
                val result = mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn()
                val json = mapper.readTree(result.response.contentAsString)
                json.path("userId").asLong() shouldBe userId
                json.path("name").asText() shouldBe "프로필 사용자"
                json.fieldNames().asSequence().toSet() shouldBe
                    setOf("userId", "name", "membershipStatus", "generationId", "generationNumber", "position", "team")
                listOf("membershipStatus", "generationId", "generationNumber", "position", "team")
                    .forEach { json.path(it).isNull shouldBe true }
            }
        }
        `when`("승인된 기수 소속이 있으면") {
            then("그 소속의 상태·기수·직군을 본인에게 반환한다") {
                val (userId, token) = newUser()
                jdbc.update("""UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC',
                    role='PLAYER', reviewed_at=CURRENT_TIMESTAMP WHERE user_id=?""".trimIndent(), userId)
                val generationNumber = 900_000 + sequence.incrementAndGet()
                val activityStart = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(activity_ended_at) + 1, DATE '2100-01-01') FROM generations",
                    LocalDate::class.java,
                )!!
                val generationId = jdbc.queryForObject(
                    """INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                       VALUES (?, '프로필 HTTP 기수', ?, ?) RETURNING id""".trimIndent(),
                    Long::class.java, generationNumber, activityStart, activityStart.plusDays(5),
                )!!
                generationIds += generationId
                jdbc.update("""INSERT INTO memberships(user_id, generation_id, joined_as, status, position,
                    joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', 'SERVER', now(), now())""".trimIndent(),
                    userId, generationId)
                val teamId = jdbc.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, ?) RETURNING id",
                    Long::class.java, generationId, "프로필 팀")!!
                jdbc.update("UPDATE memberships SET team_id = ? WHERE user_id = ? AND generation_id = ?", teamId, userId, generationId)
                mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.team.teamId").value(teamId))
                    .andExpect(jsonPath("$.team.teamName").value("프로필 팀"))
                    .andExpect(jsonPath("$.userId").value(userId))
                    .andExpect(jsonPath("$.membershipStatus").value("PLAYER"))
                    .andExpect(jsonPath("$.generationId").value(generationId))
                    .andExpect(jsonPath("$.generationNumber").value(generationNumber))
                    .andExpect(jsonPath("$.position").value("SERVER"))
                jdbc.update("""UPDATE memberships SET status='WITHDRAWN', withdrawn_at=now(),
                    status_changed_at=now() WHERE user_id=?""".trimIndent(), userId)
                mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            }
        }
        `when`("토큰이 없거나 무효하면") {
            then("401을 반환한다") {
                listOf(null, "Bearer invalid-profile-token").forEach { authorization ->
                    val request = get("/api/users/me")
                    if (authorization != null) request.header(HttpHeaders.AUTHORIZATION, authorization)
                    mockMvc.perform(request)
                        .andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                }
                mockMvc.perform(head("/api/users/me"))
                    .andExpect(status().isUnauthorized)
            }
        }
        `when`("계정이 삭제된 뒤 기존 토큰으로 다시 조회하면") {
            then("인증 단계에서 401로 거절한다") {
                val (userId, token) = newUser()
                jdbc.update("UPDATE users SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", userId)
                mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            }
        }
    }
})
