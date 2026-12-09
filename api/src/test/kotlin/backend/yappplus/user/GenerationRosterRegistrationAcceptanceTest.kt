package backend.yappplus.user

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiAcceptanceTest
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.LocalDate

@ApiAcceptanceTest
@ApplyExtension(SpringExtension::class)
internal class GenerationRosterRegistrationAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper,
) : BehaviorSpec({
    var fixtureStaffId: Long? = null
    val fixtureGenerationIds = mutableListOf<Long>()

    afterSpec {
        deleteRosterAcceptanceFixtures(jdbc, fixtureGenerationIds, fixtureStaffId)
    }

    given("로그인한 Staff와 등록 대상 기수") {
        val actorId = requireNotNull(jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES ('roster-acceptance-staff', '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
            Long::class.java,
        )).also { fixtureStaffId = it }
        val generationId = requireNotNull(jdbc.queryForObject(
            """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
               VALUES (9921, '9921기', ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
        )).also(fixtureGenerationIds::add)
        val loginResponse = mockMvc.perform(post("/api/admin/auth/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"loginId":"roster-acceptance-staff","password":"test-password"}"""))
            .andExpect(status().isOk).andReturn()
        val token = objectMapper.readTree(loginResponse.response.contentAsString)["accessToken"].asText()

        `when`("유효한 JSON 명단을 전송하면") {
            then("공개 HTTP 경계에서 201을 반환하고 원자적으로 저장한다") {
                mockMvc.perform(post("/api/admin/generations/$generationId/roster-registrations")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(generationId, "PLAYER")))
                    .andExpect(status().isCreated)
                    .andExpect(jsonPath("$.createdCount").value(1))
                    .andExpect(jsonPath("$.rows[0].action").value("CREATED"))
                jdbc.queryForObject(
                    "SELECT roster_role FROM generation_roster_entries WHERE generation_id = ? AND phone_number = '+821012345678'",
                    String::class.java, generationId,
                ) shouldBe "PLAYER"
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ? AND registered_by_staff_id = ?",
                    Int::class.java, generationId, actorId,
                ) shouldBe 1
            }
        }

        `when`("지원하지 않는 역할을 전송하면") {
            then("422 행 오류를 반환하고 저장하지 않는다") {
                val beforeCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ?",
                    Int::class.java, generationId,
                )
                mockMvc.perform(post("/api/admin/generations/$generationId/roster-registrations")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(generationId, "ADMIN")))
                    .andExpect(status().isUnprocessableEntity)
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("role"))
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM generation_roster_registrations WHERE generation_id = ?",
                    Int::class.java, generationId,
                ) shouldBe beforeCount
            }
        }
    }
})

private fun body(generationId: Long, role: String) =
    """{"generationId":$generationId,"entries":[{"clientRowId":"row-1","generationId":$generationId,"name":"홍길동","phoneNumber":"010-1234-5678","position":"SERVER","role":"$role"}]}"""
