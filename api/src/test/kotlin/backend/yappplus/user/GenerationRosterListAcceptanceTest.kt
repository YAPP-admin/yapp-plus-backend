package backend.yappplus.user

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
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
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class GenerationRosterListAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper,
) : BehaviorSpec({
    given("같은 시각에 등록된 기수 명단 21건") {
        val staffId = requireNotNull(jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES ('roster-list-staff', crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java,
        ))
        val generationId = rosterListGeneration(jdbc, 9977)
        val otherGenerationId = rosterListGeneration(jdbc, 9978)
        val token = objectMapper.readTree(mockMvc.perform(post("/api/admin/auth/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"loginId":"roster-list-staff","password":"test-password"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString)["accessToken"].asText()
        val createdAt = Timestamp.from(Instant.parse("2026-11-01T10:00:00.123456Z"))
        val ids = (1..21).map { index ->
            requireNotNull(jdbc.queryForObject(
                """INSERT INTO generation_roster_entries
                   (generation_id, name, phone_number, position, roster_role, status, registered_by_staff_id, created_at, updated_at)
                   VALUES (?, ?, ?, 'SERVER', 'PLAYER', 'AVAILABLE', ?, ?, ?) RETURNING id""".trimIndent(),
                Long::class.java, generationId, "회원$index", "+82100000${index.toString().padStart(4, '0')}", staffId, createdAt, createdAt,
            ))
        }
        jdbc.update(
            """INSERT INTO generation_roster_entries
               (generation_id, name, phone_number, position, roster_role, status, registered_by_staff_id, created_at, updated_at)
               VALUES (?, '다른 기수', '+821099999999', 'SERVER', 'PLAYER', 'AVAILABLE', ?, ?, ?)""".trimIndent(),
            otherGenerationId, staffId, createdAt, createdAt,
        )

        `when`("첫 페이지와 다음 페이지를 조회하면") {
            then("동일 시각에서도 정확히 20건과 남은 1건을 반환한다") {
                val first = mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items.length()").value(20))
                    .andExpect(jsonPath("$.items[0].rosterEntryId").value(ids.last()))
                    .andExpect(jsonPath("$.items[0].phoneNumber").value("+821000000021"))
                    .andExpect(jsonPath("$.items[0].status").value("AVAILABLE"))
                    .andReturn()
                val cursor = objectMapper.readTree(first.response.contentAsString)["nextCursor"].asText()
                val second = mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("cursor", cursor))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].rosterEntryId").value(ids.first()))
                    .andReturn()
                objectMapper.readTree(second.response.contentAsString)["nextCursor"].isNull shouldBe true

                mockMvc.perform(get("/api/admin/generations/$otherGenerationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("cursor", cursor))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ROSTER_LIST_REQUEST"))
            }
        }

        `when`("명단이 매칭 또는 취소되면") {
            then("후속 조회에서 제외된다") {
                val first = mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn()
                val cursor = objectMapper.readTree(first.response.contentAsString)["nextCursor"].asText()
                jdbc.update("UPDATE generation_roster_entries SET status = 'MATCHED', matched_at = CURRENT_TIMESTAMP WHERE id = ?", ids.first())
                mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("cursor", cursor))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items.length()").value(0))
            }
        }

        `when`("인증·입력이 유효하지 않으면") {
            then("401·400·404로 구분한다") {
                mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries"))
                    .andExpect(status().isUnauthorized)
                mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                    .andExpect(status().isUnauthorized)
                mockMvc.perform(get("/api/admin/generations/$generationId/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("cursor", "invalid"))
                    .andExpect(status().isBadRequest)
                mockMvc.perform(get("/api/admin/generations/0/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ROSTER_LIST_REQUEST"))
                mockMvc.perform(get("/api/admin/generations/not-a-number/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ROSTER_LIST_REQUEST"))
                mockMvc.perform(get("/api/admin/generations/999999999/roster-entries")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("GENERATION_NOT_FOUND"))
            }
        }
    }
})

private fun rosterListGeneration(jdbc: JdbcTemplate, number: Int): Long = requireNotNull(jdbc.queryForObject(
    """INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
       VALUES (?, ?, ?, ?) RETURNING id""".trimIndent(),
    Long::class.java, number, "${number}기", LocalDate.of(2100 + number - 9977, 1, 1), LocalDate.of(2100 + number - 9977, 12, 31),
))
