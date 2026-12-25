package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.user.OidcProvider
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import java.time.LocalDate
import java.time.ZoneOffset

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, GatheringThumbnailTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
internal class GatheringParticipantsAcceptanceTest @Autowired constructor(
    mvc: MockMvc, jdbc: JdbcTemplate, users: UserPort, sessions: SessionPort, clock: Clock, staff: StaffAuthenticationService,
) : BehaviorSpec({
    given("COM-03·MEM-05 소모임에 다양한 기수의 참여자가 있을 때") {
        then("모임장과 유효한 멤버만 정렬하여 본인과 비멤버에게 같은 명단을 제공한다") {
            val now = clock.instant().atOffset(ZoneOffset.UTC)
            fun user(index: Int, name: String) = users.create(
                name, "+82105570430$index", OidcIdentity(OidcProvider.GOOGLE, "gathering-participants-$index", null),
            ).id
            val first = user(1, "동시 가입 첫째")
            val second = user(2, "동시 가입 둘째")
            val leader = user(3, "모임장")
            val earlier = user(4, "가장 먼저 가입")
            val withdrawn = user(5, "앱 탈퇴 회원")
            val expelled = user(6, "제적 회원")
            val outsider = user(7, "다른 모임 사용자")
            val pending = user(8, "승인 대기")
            listOf(leader, outsider).forEach {
                jdbc.update(
                    "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
                    now, it,
                )
            }
            fun generation(number: Int, year: Int) = jdbc.queryForObject(
                "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, '참여자 검증 기수', ?, ?) RETURNING id",
                Long::class.java, number, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31),
            )!!
            fun membership(userId: Long, generationId: Long, position: String, withdrawnMembership: Boolean = false) {
                jdbc.update(
                    """
                    INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at, withdrawn_at)
                    VALUES (?, ?, 'PLAYER', ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    userId, generationId, if (withdrawnMembership) "WITHDRAWN" else "PLAYER",
                    position, now, now, now.takeIf { withdrawnMembership },
                )
            }
            val older = generation(19601, 2160)
            val latest = generation(19602, 2161)
            val invalidLatest = generation(19603, 2162)
            membership(first, older, "SERVER")
            membership(first, latest, "IOS")
            membership(first, invalidLatest, "DESIGN", withdrawnMembership = true)
            membership(expelled, latest, "SERVER", withdrawnMembership = true)

            fun gathering(leaderId: Long, deleted: Boolean = false) = jdbc.queryForObject(
                """
                INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                        created_at, recruitment_closes_at, deleted_at)
                VALUES (?, '책 모임', '매주 한 권', 'gathering/cover', 7, ?, ?, ?) RETURNING id
                """.trimIndent(),
                Long::class.java, leaderId, now.minusHours(2), now.plusHours(1), now.takeIf { deleted },
            )!!
            val visible = gathering(leader)
            val deleted = gathering(leader, deleted = true)
            gathering(outsider)
            listOf(second, first, earlier, withdrawn, expelled).forEach {
                jdbc.update(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    visible, leader, it, if (it == earlier) now.minusMinutes(1) else now,
                )
            }
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, withdrawn)

            fun request(id: Long, userId: Long) = mvc.perform(
                get("/api/gatherings/$id/participants").header(
                    HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(userId, clock.instant()).accessToken}",
                ),
            )
            val mapper = JsonMapper.builder().build()
            val payloads = listOf(leader, outsider).map {
                val response = request(visible, it).andExpect(status().isOk)
                    .andExpect(jsonPath("$.id").value(visible))
                    .andExpect(jsonPath("$.title").value("책 모임"))
                    .andExpect(jsonPath("$.subtitle").value("매주 한 권"))
                    .andExpect(jsonPath("$.thumbnailReference").value("https://images.example.test/gathering/cover"))
                    .andExpect(jsonPath("$.participantCount").value(4))
                    .andExpect(jsonPath("$.capacity").value(7))
                    .andReturn().response
                mapper.readTree(response.contentAsString)
            }
            payloads.first() shouldBe payloads.last()
            val listResponse = mvc.perform(
                get("/api/gatherings").header(
                    HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(outsider, clock.instant()).accessToken}",
                ),
            ).andExpect(status().isOk).andReturn().response
            val card = mapper.readTree(listResponse.contentAsString).path("items").single { it.path("id").asLong() == visible }
            card.path("thumbnailReference") shouldBe payloads.first().path("thumbnailReference")

            val participants = payloads.first().path("participants")
            participants.map { it.path("name").asText() } shouldBe listOf("모임장", "가장 먼저 가입", "동시 가입 첫째", "동시 가입 둘째")
            participants.map { it.path("role").asText() } shouldBe listOf("LEADER", "MEMBER", "MEMBER", "MEMBER")
            participants[2].path("generationNumber").asInt() shouldBe 19602
            participants[2].path("position").asText() shouldBe "IOS"
            participants[3].path("generationNumber").isNull shouldBe true
            participants[3].path("position").isNull shouldBe true

            val login = "admin-gathering-members"
            jdbc.update("INSERT INTO staff (login_id, password_hash) VALUES (?, ?)", login, STAFF_TEST_PASSWORD_HASH)
            val token = staff.login(StaffLoginCommand(login, "test-password")).accessToken
            val path = "/api/admin/gatherings/{gatheringId}/members"
            fun adminRequest(id: Long) = mvc.perform(get(path, id).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
            adminRequest(visible).andExpect(status().isOk)
                .andExpect(jsonPath("$.gatheringId").value(visible))
                .andExpect(jsonPath("$.members.length()").value(4))
                .andExpect(jsonPath("$.members[0].userId").value(leader))
                .andExpect(jsonPath("$.members[0].role").value("LEADER"))
                .andExpect(jsonPath("$.members[2].userId").value(first))
                .andExpect(jsonPath("$.members[2].generationId").value(latest))
                .andExpect(jsonPath("$.members[2].membershipStatus").value("PLAYER"))
                .andExpect(jsonPath("$.members[3].generationId").value(null as Any?))
            participants[0].has("userId") shouldBe false
            adminRequest(deleted).andExpect(status().isNotFound)
            adminRequest(0).andExpect(status().isBadRequest)
            mvc.perform(get(path, visible)).andExpect(status().isUnauthorized)
            mvc.perform(get(path, visible).header(HttpHeaders.AUTHORIZATION, "Bearer ${sessions.issue(leader, clock.instant()).accessToken}"))
                .andExpect(status().isUnauthorized)
            val spec = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val operation = mapper.readTree(spec.contentAsString).path("paths").path(path).path("get")
            operation.path("security").any { it.has("staffBearerAuth") } shouldBe true

            request(visible, pending).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            request(Long.MAX_VALUE, outsider).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
            request(deleted, outsider).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
        }
    }

    given("앱이 생성된 OpenAPI에서 소모임 참여자 계약을 조회할 때") {
        then("Bearer 인증과 경로 변수, 성공·오류 응답과 참여자 스키마를 제공한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val doc = JsonMapper.builder().build().readTree(response.contentAsString)
            val operation = doc.at("/paths/~1api~1gatherings~1{gatheringId}~1participants/get")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("parameters").any {
                it.path("name").asText() == "gatheringId" && it.path("in").asText() == "path" && it.path("required").asBoolean()
            } shouldBe true
            operation.path("responses").fieldNames().asSequence().toSet().containsAll(setOf("200", "400", "401", "403", "404", "503")) shouldBe true
            listOf("GatheringCardResponse", "GatheringParticipantsResponse").forEach { schema ->
                val thumbnail = doc.at("/components/schemas/$schema/properties/thumbnailReference")
                thumbnail.path("type").asText() shouldBe "string"
                thumbnail.path("example").asText() shouldBe GATHERING_THUMBNAIL_EXAMPLE
                thumbnail.path("description").asText() shouldBe GATHERING_THUMBNAIL_DESCRIPTION
                doc.at("/components/schemas/$schema/required").any { it.asText() == "thumbnailReference" } shouldBe true
            }
            doc.at("/components/schemas/GatheringParticipantResponse/required").map { it.asText() }.toSet() shouldBe
                setOf("name", "role", "generationNumber", "position")
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class GatheringThumbnailTestConfiguration {
    @Bean
    @Primary
    fun thumbnailTestStorage() = GatheringPhotoReadPort { key -> "https://images.example.test/$key" }
}
