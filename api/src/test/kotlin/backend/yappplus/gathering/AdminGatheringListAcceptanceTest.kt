package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.user.OidcProvider
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, AdminGatheringListClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
internal class AdminGatheringListAcceptanceTest @Autowired constructor(
    mvc: MockMvc, jdbc: JdbcTemplate, users: UserPort, sessions: SessionPort, staff: StaffAuthenticationService,
) : BehaviorSpec({
    val mapper = JsonMapper.builder().build()

    given("ADM-01에 따라 Staff가 참여 대상 기수의 소모임을 조회할 때") {
        then("두 탭의 검색 집계와 마감 정각의 상태를 반환하고 생성 시각 동률에도 페이지가 이어진다") {
            val leader = users.create("책 모임장", "+821055703771", OidcIdentity(OidcProvider.GOOGLE, "admin-gathering-leader", null))
            val member = users.create("참여자", "+821055703772", OidcIdentity(OidcProvider.GOOGLE, "admin-gathering-member", null))
            val now = ADMIN_LIST_NOW.atOffset(ZoneOffset.UTC)
            val target = generation(jdbc, 82371, LocalDate.of(2025, 1, 1))
            val other = generation(jdbc, 82372, LocalDate.of(2025, 7, 1))
            val auth = staffAuthorization(jdbc, staff, "admin-gathering-list")

            fun create(
                title: String = "Study 책",
                generationIds: List<Long> = listOf(target),
                createdMinutesAgo: Long = 30,
                closeMinutesFromNow: Long = 30,
                endsNow: Boolean = false,
                deleted: Boolean = false,
            ): Long {
                val id = checkNotNull(jdbc.queryForObject(
                    """
                    INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                            created_at, recruitment_closes_at, activity_ended_at, deleted_at)
                    VALUES (?, ?, '매주 한 권', 'gathering/cover', 4, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, leader.id, title, now.minusMinutes(createdMinutesAgo),
                    now.plusMinutes(closeMinutesFromNow), now.takeIf { endsNow }, now.takeIf { deleted },
                ))
                generationIds.forEach { generationId ->
                    jdbc.update("INSERT INTO gathering_target_generations VALUES (?, ?)", id, generationId)
                }
                jdbc.update("UPDATE gatherings SET opening_generation_id = ? WHERE id = ?", generationIds.firstOrNull(), id)
                return id
            }

            fun addBeforeClose(id: Long) {
                jdbc.update(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    id, leader.id, member.id, now.minusMinutes(10),
                )
            }

            fun request(
                generationId: Long = target,
                tab: String? = null,
                query: String = " study ",
                cursor: String? = null,
            ): JsonNode {
                val req = get("/api/admin/gatherings").header(HttpHeaders.AUTHORIZATION, auth)
                    .param("generationId", generationId.toString()).param("query", query)
                tab?.let { req.param("tab", it) }
                cursor?.let { req.param("cursor", it) }
                return mapper.readTree(mvc.perform(req).andExpect(status().isOk).andReturn().response.contentAsString)
            }

            val active = create(generationIds = listOf(target, other), createdMinutesAgo = 120, closeMinutesFromNow = 0)
            addBeforeClose(active)
            jdbc.update("INSERT INTO gathering_target_member_categories VALUES (?, 'PLAYER')", active)
            jdbc.update(
                """
                INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, body, photo_references)
                VALUES (?, ?, 1, ?, '인증', ARRAY['cover'])
                """.trimIndent(), active, leader.id, now,
            )
            val recruiting = List(21) { create() }
            val rejected = create(closeMinutesFromNow = 0)
            val ended = create(createdMinutesAgo = 100, closeMinutesFromNow = -5, endsNow = true)
            addBeforeClose(ended)
            val running = create(title = "달리기")
            create(generationIds = listOf(other))
            val unrestricted = create(generationIds = emptyList())
            val unrestrictedEnded = create(generationIds = emptyList(), closeMinutesFromNow = 0)
            create(deleted = true)

            val first = request()
            first.path("operatingCount").asLong() shouldBe 23L
            first.path("endedCount").asLong() shouldBe 3L
            first.path("items").map { it.path("id").asLong() } shouldBe listOf(active, unrestricted) + recruiting.asReversed().take(18)
            first.path("items").first().let {
                it.path("status").asText() shouldBe "ACTIVE"
                it.path("leaderName").asText() shouldBe "책 모임장"
                it.path("participantCount").asInt() shouldBe 2
                it.path("capacity").asInt() shouldBe 4
                it.path("currentWeekStatus").asText() shouldBe "COMPLETED"
                it.path("participationTarget").path("generations").map { gen -> gen.path("generationId").asLong() } shouldBe listOf(other, target)
                it.path("participationTarget").path("memberCategories").first().asText() shouldBe "PLAYER"
            }
            first.path("items")[1].path("participationTarget").isNull shouldBe true
            first.path("items")[2].path("currentWeekStatus").isNull shouldBe true
            val cursor = first.path("nextCursor").asText()
            val second = request(cursor = cursor)
            second.path("items").map { it.path("id").asLong() } shouldBe recruiting.take(3).asReversed()
            second.path("nextCursor").isNull shouldBe true
            second.path("operatingCount").asLong() shouldBe 23L
            val completed = request(tab = "ENDED")
            completed.path("items").all { it.path("currentWeekStatus").isNull } shouldBe true
            completed.path("items").map { it.path("id").asLong() to it.path("status").asText() } shouldBe
                listOf(unrestrictedEnded to "REJECTED", rejected to "REJECTED", ended to "ENDED")
            request(generationId = other).path("operatingCount").asLong() shouldBe 2L
            request(generationId = other).path("endedCount").asLong() shouldBe 1L
            val byLeader = request(query = "  모임장  ")
            byLeader.path("operatingCount").asLong() shouldBe 24L
            byLeader.path("endedCount").asLong() shouldBe 3L
            val leaderPage = request(query = "모임장", cursor = byLeader.path("nextCursor").asText())
            val leaderIds = (byLeader.path("items") + leaderPage.path("items")).map { it.path("id").asLong() }
            leaderIds.size shouldBe 24
            leaderIds.contains(running) shouldBe true
            request(tab = "ENDED", query = "모임장").path("items").size() shouldBe 3
            val byBoth = request(query = "책")
            byBoth.path("operatingCount").asLong() shouldBe 24L
            byBoth.path("endedCount").asLong() shouldBe 3L
            val empty = request(query = "%")
            empty.path("items").size() shouldBe 0
            empty.path("operatingCount").asLong() shouldBe 0L
            empty.path("endedCount").asLong() shouldBe 0L

            mvc.perform(get("/api/admin/gatherings").header(HttpHeaders.AUTHORIZATION, auth)
                .param("generationId", other.toString()).param("query", "study").param("cursor", cursor))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
        }
    }

    given("독립 Staff 인증과 목록 입력 계약을 확인할 때") {
        then("앱 토큰을 거절하고 기수 필수 여부와 탭 기본값을 OpenAPI에 표시한다") {
            val user = users.create("앱 사용자", "+821055703773", OidcIdentity(OidcProvider.GOOGLE, "admin-gathering-app-user", null))
            val appToken = sessions.issue(user.id, ADMIN_LIST_NOW).accessToken
            mvc.perform(get("/api/admin/gatherings").param("generationId", "1"))
                .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            mvc.perform(get("/api/admin/gatherings").param("generationId", "1").header(HttpHeaders.AUTHORIZATION, "Bearer $appToken"))
                .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))

            val auth = staffAuthorization(jdbc, staff, "admin-gathering-contract")
            mvc.perform(get("/api/admin/gatherings").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))

            val doc = mapper.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
            val operation = doc.at("/paths/~1api~1admin~1gatherings/get")
            operation.path("security").any { it.has("staffBearerAuth") } shouldBe true
            val parameters = operation.path("parameters").associateBy { it.path("name").asText() }
            parameters.keys shouldBe setOf("generationId", "tab", "query", "cursor")
            parameters.getValue("query").path("description").asText().contains("모임장 이름") shouldBe true
            parameters.getValue("generationId").path("required").asBoolean() shouldBe true
            parameters.getValue("tab").at("/schema/default").asText() shouldBe "OPERATING"
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe setOf("200", "400", "401", "503")
        }
    }
})

private val ADMIN_LIST_NOW = Instant.parse("2026-12-17T00:00:00Z")

@TestConfiguration(proxyBeanMethods = false)
internal class AdminGatheringListClockConfiguration {
    @Bean
    @Primary
    fun adminGatheringListTestClock(): Clock = Clock.fixed(ADMIN_LIST_NOW, ZoneOffset.UTC)
}

private fun generation(jdbc: JdbcTemplate, number: Int, startsAt: LocalDate): Long = checkNotNull(jdbc.queryForObject(
    """
    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
    VALUES (?, '소모임 목록 테스트 기수', ?, ?) RETURNING id
    """.trimIndent(), Long::class.java, number, startsAt, startsAt.plusMonths(6).minusDays(1),
))

private fun staffAuthorization(jdbc: JdbcTemplate, staff: StaffAuthenticationService, login: String): String {
    jdbc.update("INSERT INTO staff (login_id, password_hash) VALUES (?, ?)", login, STAFF_TEST_PASSWORD_HASH)
    return "Bearer ${staff.login(StaffLoginCommand(login, "test-password")).accessToken}"
}
