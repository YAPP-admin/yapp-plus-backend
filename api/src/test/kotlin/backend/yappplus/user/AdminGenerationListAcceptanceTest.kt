package backend.yappplus.user

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

// A separate context provides an empty generations table without clearing other acceptance fixtures.
@SpringBootTest(classes = [YappplusApplication::class], properties = ["spring.application.name=admin-generation-list-test"])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGenerationListAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val mapper: ObjectMapper,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    val tx = TransactionTemplate(transactionManager)
    fun rollback(action: () -> Unit) = tx.executeWithoutResult { status ->
        try { action() } finally { status.setRollbackOnly() }
    }

    fun staffToken(): String {
        jdbc.update("INSERT INTO staff(login_id, password_hash) VALUES ('generation-list-test', '$STAFF_TEST_PASSWORD_HASH')")
        val response = mvc.perform(post("/api/admin/auth/sessions").contentType(MediaType.APPLICATION_JSON)
            .content("""{"loginId":"generation-list-test","password":"test-password"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return mapper.readTree(response)["accessToken"].asText()
    }

    fun userSession(): Pair<Long, String> {
        val user = jdbc.queryForObject("INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('테스트회원', '+821055550001', 'GOOGLE', ?) RETURNING id", Long::class.java, UUID.randomUUID().toString())!!
        val userToken = "user-${UUID.randomUUID()}"
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
            VALUES (?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), user, hash(userToken), hash("refresh-$userToken"),
            Timestamp.from(Instant.parse("2099-01-01T00:00:00Z")), Timestamp.from(Instant.parse("2099-02-01T00:00:00Z")))
        return user to userToken
    }

    given("로그인한 STAFF의 전체 기수 선택 목록") {
        then("기수가 없어도 200과 빈 배열을 반환한다") {
            rollback {
                mvc.perform(get("/api/admin/generations").header(HttpHeaders.AUTHORIZATION, "Bearer ${staffToken()}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.generations").isEmpty)
            }
        }

        then("STAFF 소속과 활동 기간 제한 없이 과거 현재 미래 기수를 최신 번호순으로 반환한다") {
            rollback {
                val token = staffToken()
                val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
                val ids = mutableMapOf<Int, Long>()
                val dates = mapOf(30 to today.plusYears(1), 28 to today.minusYears(1), 29 to today)
                dates.entries.forEachIndexed { index, (number, date) ->
                    ids[number] = jdbc.queryForObject(
                        "INSERT INTO generations(number, name, activity_started_at, activity_ended_at, created_at) VALUES (?, ?, ?, ?, ?) RETURNING id",
                        Long::class.java, number, "${number}기", date, date.plusDays(10),
                        Timestamp.from(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(index.toLong())),
                    )!!
                }
                val response = mvc.perform(get("/api/admin/generations").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.generations.length()").value(3))
                listOf(30, 29, 28).forEachIndexed { index, number ->
                    response.andExpect(jsonPath("$.generations[$index].generationNumber").value(number))
                        .andExpect(jsonPath("$.generations[$index].generationId").value(ids.getValue(number)))
                        .andExpect(jsonPath("$.generations[$index].generationName").value("${number}기"))
                    val start = dates.getValue(number)
                    mvc.perform(get("/api/admin/generations/{generationId}", ids.getValue(number))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.generationId").value(ids.getValue(number)))
                        .andExpect(jsonPath("$.generationNumber").value(number))
                        .andExpect(jsonPath("$.activityStartDate").value(start.toString()))
                        .andExpect(jsonPath("$.activityEndDate").value(start.plusDays(10).toString()))
                        .andExpect(jsonPath("$.current").value(number == 29))
                }
            }
        }

        then("인증 없음 무효 토큰과 유효한 일반 사용자 토큰은 모두 401로 거절한다") {
            rollback {
                val (_, userToken) = userSession()
                listOf(null, "invalid-token", userToken).forEach { token ->
                    val request = get("/api/admin/generations")
                    token?.let { request.header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
                    mvc.perform(request).andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                }
            }
        }
    }
    given("앱 사용자의 전체 기수 목록") {
        then("승인된 사용자는 소속 없이도 빈 목록과 과거·현재·미래 기수의 번호 역순 목록을 조회한다") {
            rollback {
                val (userId, token) = userSession()
                jdbc.update(
                    "INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now())",
                    userId,
                )
                fun list() = mvc.perform(get("/api/generations").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                list().andExpect(jsonPath("$.generations").isEmpty)
                val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
                val generations = listOf(30 to today.plusYears(1), 28 to today.minusYears(1), 29 to today)
                    .associate { (number, date) ->
                        number to jdbc.queryForObject(
                            "INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,?,?,?) RETURNING id",
                            Long::class.java, number, "${number}기", date, date.plusDays(10),
                        )!!
                    }
                val result = list().andExpect(jsonPath("$.generations.length()").value(3))
                listOf(30, 29, 28).forEachIndexed { index, number ->
                    result.andExpect(jsonPath("$.generations[$index].generationId").value(generations.getValue(number)))
                        .andExpect(jsonPath("$.generations[$index].generationNumber").value(number))
                        .andExpect(jsonPath("$.generations[$index].generationName").value("${number}기"))
                }
            }
        }

        then("미인증 요청은 401로 거절하고 가입 대기 및 반려 계정은 승인 오류로 거절한다") {
            rollback {
                mvc.perform(get("/api/generations")).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                val (userId, token) = userSession()
                jdbc.update("INSERT INTO members(user_id) VALUES (?)", userId)
                fun approvalRequired() = mvc.perform(
                    get("/api/generations").header(HttpHeaders.AUTHORIZATION, "Bearer $token"),
                ).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
                approvalRequired()
                staffToken()
                jdbc.update(
                    """UPDATE members SET review_status='REJECTED',review_source='STAFF',reviewed_at=now(),
                        reviewed_by_staff_id=(SELECT id FROM staff WHERE login_id='generation-list-test'),
                        rejection_reason='심사 반려' WHERE user_id=?""",
                    userId,
                )
                approvalRequired()
            }
        }
    }
})
