package backend.yappplus.gathering

import backend.yappplus.gathering.application.AllGatheringQueries
import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import org.mockito.Mockito.mock

import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringParticipant
import backend.yappplus.gathering.application.GatheringParticipantRole
import backend.yappplus.gathering.application.GatheringParticipants
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.gathering.application.GatheringSummary
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@WebMvcTest(controllers = [GatheringListController::class, GatheringParticipantsController::class])
@Import(GatheringListControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class GatheringListControllerTest @Autowired constructor(mvc: MockMvc) : BehaviorSpec({
    val mapper = JsonMapper.builder().build()
    given("앱이 소모임 참여자 탭을 열 때") {
        then("현재 인원과 빈 기수 값을 직렬화하고 권한과 ID 오류를 구분한다") {
            fun participants(id: String, token: String = "approved") = mvc.perform(
                get("/api/gatherings/$id/participants").header(HttpHeaders.AUTHORIZATION, "Bearer $token"),
            )
            val result = participants("1").andExpect(status().isOk)
                .andExpect(jsonPath("$.participantCount").value(1))
                .andExpect(jsonPath("$.capacity").value(5))
                .andExpect(jsonPath("$.participants[0].role").value("LEADER"))
                .andReturn().response
            val leader = mapper.readTree(result.contentAsString).at("/participants/0")
            leader.path("generationNumber").isNull shouldBe true
            leader.path("position").isNull shouldBe true
            participants("0").andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            participants("invalid").andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            participants("2").andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
            participants("1", "pending").andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            mvc.perform(get("/api/gatherings/1/participants")).andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        }
    }

    fun list(token: String = "approved", filter: String = "ALL", cursor: String? = null) = mvc.perform(
        get("/api/gatherings").header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("filter", filter).apply {
            cursor?.let { param("cursor", it) }
        },
    )

    given("어느 소모임에도 속하지 않는 승인 사용자가 모임을 탐색할 때") {
        then("카드 20건과 다음 커서를 반환하며 같은 필터에서 나머지 항목을 조회한다") {
            val first = list()
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.items[0].type").value("GATHERING"))
                .andExpect(jsonPath("$.items[0].id").value(1))
                .andExpect(jsonPath("$.items[0].title").value("책 모임"))
                .andExpect(jsonPath("$.items[0].subtitle").value("매주 한 권"))
                .andExpect(jsonPath("$.items[0].thumbnailReference").value("https://images.example.test/gathering/cover"))
                .andExpect(jsonPath("$.items[0].recruitmentStatus").value("RECRUITING"))
                .andExpect(jsonPath("$.items[0].recruitmentClosesAt").value("2026-12-18T00:00:00Z"))
                .andExpect(jsonPath("$.items[0].participantCount").value(1))
                .andExpect(jsonPath("$.items[0].capacity").value(5))
                .andReturn()
            val cursor = mapper.readTree(first.response.contentAsString).get("nextCursor").asText()

            val last = list(cursor = cursor)
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(21))
                .andExpect(jsonPath("$.items[0].recruitmentStatus").value("CLOSED"))
                .andReturn()
            mapper.readTree(last.response.contentAsString).get("nextCursor").isNull shouldBe true

            list(filter = "GATHERING", cursor = cursor)
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            list(token = "another", cursor = cursor)
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            list(token = "withdrawn", cursor = cursor)
                .andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
        }
    }

    given("소모임 필터로 첫 페이지를 조회했을 때") {
        then("소모임 커서로 진행 중 카드를 조회하고 같은 커서를 전체 필터에서 거부한다") {
            val first = list(filter = "GATHERING").andExpect(status().isOk).andReturn()
            val cursor = mapper.readTree(first.response.contentAsString).path("nextCursor").asText()
            list(filter = "GATHERING", cursor = cursor)
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(21))
                .andExpect(jsonPath("$.items[0].recruitmentStatus").value("CLOSED"))
            list(cursor = cursor).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
        }
    }

    given("전체 필터 변경 전에 발급된 소모임 전용 커서가 있을 때") {
        then("기존 순서대로 남은 소모임을 반환한다") {
            val raw = "gathering-list-v1|1|ALL|$LIST_TIME|${LIST_TIME.plusSeconds(86_400)}|20"
            val cursor = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
            list(cursor = cursor)
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].type").value("GATHERING"))
                .andExpect(jsonPath("$.items[0].id").value(21))
                .andExpect(jsonPath("$.nextCursor").isEmpty)
        }
    }

    given("잘못된 조회 조건이나 인증 상태로 요청할 때") {
        then("필터와 커서 형식 오류를 공통 오류 응답으로 반환한다") {
            list(filter = "FLASH").andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            list(cursor = "!").andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
        }

        then("토큰이 없는 요청과 가입 승인 전 사용자를 거절한다") {
            mvc.perform(get("/api/gatherings")).andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            list(token = "pending").andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class GatheringListControllerTestConfiguration {
    @Bean
    fun clock(): Clock = Clock.fixed(LIST_TIME, ZoneOffset.UTC)

    @Bean
    fun authentication() = AccessTokenAuthenticationPort { token, _ ->
        when (token) {
            "approved" -> UserId(1)
            "pending" -> UserId(2)
            "withdrawn" -> UserId(3)
            "another" -> UserId(4)
            else -> null
        }
    }

    @Bean
    fun approval() = MemberApprovalAccessService { user ->
        when (user.value) {
            1L, 4L -> MemberReviewStatus.APPROVED
            2L -> MemberReviewStatus.PENDING
            else -> null
        }
    }

    @Bean
    fun authenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock, approval: MemberApprovalAccessService) =
        UserAuthenticationFilter(port, clock, approval)

    @Bean
    fun thumbnails() = GatheringThumbnailUrls { key -> "https://images.example.test/$key" }

    @Bean
    fun impromptuPort(): ImpromptuQueryPort = mock(ImpromptuQueryPort::class.java)

    @Bean
    fun impromptus(port: ImpromptuQueryPort, approval: MemberApprovalAccessService, clock: Clock) =
        ImpromptuQueries(port, approval, { error("Unexpected impromptu photo request") }, clock)

    @Bean
    fun allQueries(
        gatherings: GatheringQueryPort,
        impromptus: ImpromptuQueryPort,
        photos: ImpromptuQueries,
        approval: MemberApprovalAccessService,
    ) = AllGatheringQueries(gatherings, impromptus, photos, approval)

    @Bean
    fun queries(port: GatheringQueryPort, approval: MemberApprovalAccessService) = GatheringQueries(port, approval)

    @Bean
    fun gatheringPort(): GatheringQueryPort = object : GatheringQueryPort {
        override fun findParticipants(id: Long): GatheringParticipants? =
            if (id == 1L) GatheringParticipants(
                "책 모임", "매주 한 권", "gathering/cover", 5,
                listOf(GatheringParticipant("모임장", GatheringParticipantRole.LEADER, null, null, 1L, null, null)),
            ) else null

        override fun find(id: Long): GatheringSummary? = error("Unexpected detail query")
        override fun list(afterId: Long?, limit: Int): List<GatheringSummary> = error("Unexpected unranked query")

        override fun listByDate(asOf: Instant, after: GatheringDateKey?, limit: Int): List<GatheringSummary> =
            listByRecruitment(
                asOf, after?.let { GatheringRecruitmentAnchor(LIST_TIME.plusSeconds(86_400), it.id) }, limit, false,
            )

        override fun listByRecruitment(
            asOf: Instant,
            after: GatheringRecruitmentAnchor?,
            limit: Int,
            onlyRecruitingOrActive: Boolean,
        ): List<GatheringSummary> {
            asOf shouldBe LIST_TIME
            limit shouldBe 21
            after?.closesAt?.let { it shouldBe LIST_TIME.plusSeconds(86_400) }
            val lastId = if (onlyRecruitingOrActive) 21L else 22L
            return ((after?.id ?: 0) + 1..lastId).map { id ->
                val recruiting = id <= 20
                val closesAt = if (recruiting) LIST_TIME.plusSeconds(86_400) else LIST_TIME
                val definition = GatheringDefinition(UserId(99), "책 모임", "매주 한 권", "gathering/cover", 5, closesAt)
                val state = when {
                    recruiting -> GatheringState.RECRUITING
                    id == 21L -> GatheringState.ACTIVE
                    else -> GatheringState.REJECTED
                }
                GatheringSummary(Gathering(id, definition, LIST_TIME.minusSeconds(60)), 1, state)
            }
        }
    }
}

private val LIST_TIME = Instant.parse("2026-12-17T00:00:00Z")
