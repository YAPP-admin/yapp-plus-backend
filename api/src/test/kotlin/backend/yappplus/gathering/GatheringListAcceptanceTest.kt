package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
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
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.ZoneOffset

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
internal class GatheringListAcceptanceTest @Autowired constructor(
    mvc: MockMvc, jdbc: JdbcTemplate, users: UserPort, sessions: SessionPort, clock: Clock,
) : BehaviorSpec({
    given("앱이 OpenAPI에서 모임 목록 계약을 확인할 때") {
        then("필터 기본값·커서·카드 응답과 접근 오류를 노출한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val doc = JsonMapper.builder().build().readTree(response.contentAsString)
            val list = doc.at("/paths/~1api~1gatherings/get")
            list.path("description").asText().contains("소모임 활동 시작일·번개 개최일 내림차순") shouldBe true
            list.path("security").any { it.has("userBearerAuth") } shouldBe true
            val filter = list.path("parameters").single { it.path("name").asText() == "filter" }
            filter.path("description").asText().contains("소모임(GATHERING)") shouldBe true
            filter.path("schema").path("default").asText() shouldBe "ALL"
            filter.path("schema").path("enum").map { it.asText() } shouldBe listOf("ALL", "GATHERING", "IMPROMPTU")
            list.path("parameters").any { it.path("name").asText() == "cursor" } shouldBe true
            list.path("responses").fieldNames().asSequence().toSet().containsAll(setOf("200", "400", "401", "403", "503")) shouldBe true
            doc.at("/components/schemas/GatheringListResponse/required").map { it.asText() }.toSet() shouldBe setOf("items", "nextCursor")
            doc.at("/components/schemas/GatheringCardResponse/properties/recruitmentClosesAt/format").asText() shouldBe "date-time"
        }
    }

    given("승인된 비멤버가 실제 앱 토큰으로 소모임을 조회할 때") {
        then("소모임 필터에서 삭제·반려 항목을 제외하고 탈퇴한 토큰의 목록 접근을 막는다") {
            val now = clock.instant().atOffset(ZoneOffset.UTC)
            val leader = users.create("모임장", "+821055703501", OidcIdentity(OidcProvider.GOOGLE, "gathering-list-leader", null))
            val viewer = users.create("비멤버", "+821055703502", OidcIdentity(OidcProvider.GOOGLE, "gathering-list-viewer", null))
            jdbc.update(
                "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
                now, viewer.id,
            )
            val token = sessions.issue(viewer.id, clock.instant()).accessToken
            fun create(closesInMinutes: Long, deleted: Boolean = false): Long = checkNotNull(jdbc.queryForObject(
                """
                INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                        created_at, recruitment_closes_at, deleted_at)
                VALUES (?, '책 모임', '매주 한 권', 'gathering/cover', 3, ?, ?, ?) RETURNING id
                """.trimIndent(),
                Long::class.java, leader.id, now.minusHours(2), now.plusMinutes(closesInMinutes), now.takeIf { deleted },
            ))
            create(closesInMinutes = 60, deleted = true)
            create(closesInMinutes = -60)
            val filteredRequest = get("/api/gatherings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("filter", "GATHERING")
            mvc.perform(filteredRequest).andExpect(status().isOk).andExpect(jsonPath("$.items").isEmpty())

            val visible = create(closesInMinutes = 120)
            mvc.perform(filteredRequest)
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(visible))
                .andExpect(jsonPath("$.items[0].participantCount").value(1))
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, viewer.id)
            mvc.perform(get("/api/gatherings").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isUnauthorized)
        }
    }
})
