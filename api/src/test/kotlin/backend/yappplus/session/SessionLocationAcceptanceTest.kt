package backend.yappplus.session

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class SessionLocationAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbcTemplate: JdbcTemplate,
    private val objectMapper: ObjectMapper,
) : BehaviorSpec({
    given("인증된 운영진과 세션을 등록할 기수") {
        val generationId = jdbcTemplate.queryForObject(
            """INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
               VALUES (8765, '테스트 기수', DATE '2090-07-01', DATE '2090-12-31') RETURNING id""",
            Long::class.java,
        )!!
        val staffId = jdbcTemplate.queryForObject(
            """INSERT INTO staff(login_id, password_hash) VALUES (?, crypt('test-only', gen_salt('bf', 12))) RETURNING id""",
            Long::class.java, "location-test-${UUID.randomUUID()}",
        )!!
        val token = "location-test-${UUID.randomUUID()}"
        val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
            .joinToString("") { "%02x".format(it) }
        jdbcTemplate.update("INSERT INTO staff_sessions(session_id, staff_id, access_token_hash, created_at) VALUES (?, ?, ?, now())",
            UUID.randomUUID(), staffId, hash)
        val base = "/api/admin/generations/$generationId/sessions"

        then("STAFF 인증이 없는 생성과 수정은 401로 거절한다") {
            val body = """{"name":"인증 없는 요청","date":"2090-10-18","startTime":"14:00","endTime":"18:00","type":"TEAM"}"""
            mockMvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            mockMvc.perform(put("$base/1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
        }

        `when`("REGULAR 세션을 등록하고 장소만 수정하면") {
            val body = """{"name":"정기 세션","location":"장소명","roadAddress":"도로명주소","latitude":37.123456789,"longitude":127.123456789,"date":"2090-10-18","startTime":"14:00","endTime":"18:00","type":"REGULAR"}"""
            val created = mockMvc.perform(post(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated).andReturn()
            val sessionId = objectMapper.readTree(created.response.contentAsString)["sessionId"].asLong()
            jdbcTemplate.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.parse("2090-10-18T10:00:00Z")), sessionId)

            then("출석 마감 후에도 좌표 변경을 저장하고 기존 장소명은 유지한다") {
                val changed = body.replace("37.123456789", "37.76543219")
                mockMvc.perform(put("$base/$sessionId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content(changed))
                    .andExpect(status().isNoContent)
                val response = mockMvc.perform(get(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn()
                val item = objectMapper.readTree(response.response.contentAsString)["sessions"]
                    .first { it["sessionId"].asLong() == sessionId }
                item["location"].asText() shouldBe "장소명"
                item["roadAddress"].asText() shouldBe "도로명주소"
                item["latitude"].decimalValue() shouldBe java.math.BigDecimal("37.7654322")
                item["longitude"].decimalValue() shouldBe java.math.BigDecimal("127.1234568")
                item["detailAddress"].isNull shouldBe true
            }
        }

        then("팀 세션을 다음 날까지 등록하고 종료 날짜를 수정·조회한다") {
            val body = """{"name":"숙박 세션","startDate":"2090-11-05","endDate":"2090-11-06","startTime":"19:00","endTime":"09:00","type":"TEAM"}"""
            val result = mockMvc.perform(post(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn()
            val id = objectMapper.readTree(result.response.contentAsString)["sessionId"].asLong()
            val url = "$base/$id"
            mockMvc.perform(put(url).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("09:00", "10:00")))
                .andExpect(status().isNoContent)
            val list = mockMvc.perform(get(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andReturn()
            val item = objectMapper.readTree(list.response.contentAsString)["sessions"].first { it["sessionId"].asLong() == id }
            item["startDate"].asText() shouldBe "2090-11-05"
            item["endDate"].asText() shouldBe "2090-11-06"
            jdbcTemplate.queryForObject("SELECT ends_at FROM sessions WHERE id = ?", java.sql.Timestamp::class.java, id)?.toInstant() shouldBe
                Instant.parse("2090-11-06T01:00:00Z")
            listOf(body.replace("2090-11-06", "2090-11-05"), body.replace("\"endDate\":\"2090-11-06\",", "")).forEach { invalid ->
                mockMvc.perform(put(url).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_SESSION_REQUEST"))
            }
        }

        then("REGULAR의 누락·범위 밖 좌표와 TEAM 장소 입력을 400으로 거절한다") {
            val regular = """{"name":"잘못된 세션","location":"장소명","roadAddress":"주소","latitude":90.000000001,"longitude":127,"date":"2090-10-19","startTime":"14:00","endTime":"18:00","type":"REGULAR"}"""
            listOf(regular, regular.replace("90.000000001", "37").replace("\"longitude\":127,", ""),
                regular.replace("\"roadAddress\":\"주소\",", "")).forEach { body ->
                mockMvc.perform(post(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_SESSION_REQUEST"))
            }
            mockMvc.perform(post(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"팀 세션","location":null,"roadAddress":"주소","date":"2090-10-20","startTime":"14:00","endTime":"18:00","type":"TEAM"}"""))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_SESSION_REQUEST"))
        }

        then("기존 REGULAR과 TEAM 세션은 신규 네 값을 null로 조회한다") {
            val legacySessionId = jdbcTemplate.queryForObject(
                """INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name)
                   VALUES (?, '기존 세션', 'REGULAR', '2090-10-21 14:00+09', '2090-10-21 18:00+09', '기존 장소') RETURNING id""",
                Long::class.java, generationId,
            )!!
            mockMvc.perform(put("$base/$legacySessionId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"기존 세션","location":"기존 장소","date":"2090-10-21","startTime":"14:00","endTime":"18:00","type":"REGULAR"}"""))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_SESSION_REQUEST"))
            mockMvc.perform(post(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"팀 세션","date":"2090-10-22","startTime":"14:00","endTime":"18:00","type":"TEAM"}"""))
                .andExpect(status().isCreated)
            val response = mockMvc.perform(get(base).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andReturn()
            val items = objectMapper.readTree(response.response.contentAsString)["sessions"]
            listOf("기존 세션", "팀 세션").forEach { name ->
                val item = items.first { it["name"].asText() == name }
                listOf("roadAddress", "latitude", "longitude", "detailAddress").forEach { field ->
                    item.has(field) shouldBe true
                    item[field].isNull shouldBe true
                }
            }
        }
    }
})
