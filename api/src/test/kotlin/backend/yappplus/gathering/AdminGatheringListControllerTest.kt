package backend.yappplus.gathering

import backend.yappplus.gathering.application.AdminGatheringList
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.gathering.application.AdminGatheringListEntry
import backend.yappplus.gathering.application.AdminGatheringListResult
import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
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

@WebMvcTest(controllers = [AdminGatheringListController::class, AdminGatheringMemberController::class])
@Import(AdminGatheringListControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGatheringListControllerTest @Autowired constructor(mvc: MockMvc) : FunSpec({
    test("Staff만 소모임 명단의 사용자 ID를 조회할 수 있다") {
        val path = "/api/admin/gatherings/{gatheringId}/members"
        mvc.perform(get(path, 1)).andExpect(status().isUnauthorized)
        fun members(id: String) = mvc.perform(get(path, id).header(HttpHeaders.AUTHORIZATION, "Bearer test-staff"))
        members("1").andExpect(status().isOk)
            .andExpect(jsonPath("$.gatheringId").value(1))
            .andExpect(jsonPath("$.members[0].userId").value(1))
            .andExpect(jsonPath("$.members[0].role").value("LEADER"))
        members("2").andExpect(status().isNotFound)
        members("0").andExpect(status().isBadRequest)
        members("invalid").andExpect(status().isBadRequest)
    }

    test("Staff 목록은 기본 20건을 반환하고 같은 기수와 검색어에서 다음 페이지를 연다") {
        fun request(generationId: String, cursor: String? = null) = get("/api/admin/gatherings")
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-staff")
            .param("generationId", generationId).param("query", "  책  ").also { req ->
                cursor?.let { req.param("cursor", it) }
            }

        val response = mvc.perform(request("1"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(20))
            .andExpect(jsonPath("$.items[0].thumbnailReference").value("gathering/thumbnails/cover"))
            .andExpect(jsonPath("$.items[0].thumbnailUrl").value("https://photos.test/gathering/thumbnails/cover"))
            .andExpect(jsonPath("$.items[1].thumbnailUrl").value("https://images.test/cover.png"))
            .andExpect(jsonPath("$.items[2].thumbnailUrl").doesNotExist())
            .andExpect(jsonPath("$.items[0].status").value("RECRUITING"))
            .andExpect(jsonPath("$.operatingCount").value(21))
            .andReturn().response
        val cursor = JsonMapper.builder().build().readTree(response.contentAsString).path("nextCursor").asText()
        mvc.perform(request("1", cursor))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(1))
            .andExpect(jsonPath("$.nextCursor").doesNotExist())
        mvc.perform(request("2", cursor))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
    }

    test("Staff 토큰이 없거나 선택 기수와 탭 형식이 잘못되면 공개 오류 코드를 반환한다") {
        mvc.perform(get("/api/admin/gatherings").param("generationId", "1"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))

        listOf(get("/api/admin/gatherings"), get("/api/admin/gatherings").param("generationId", "1").param("tab", "INVALID"))
            .forEach { request ->
                mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer test-staff"))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AdminGatheringListControllerTestConfiguration {
    @Bean
    fun adminMemberQueries() = GatheringListControllerTestConfiguration().run { queries(gatheringPort(), approval()) }

    @Bean
    fun staffTokenFilter() = StaffAuthenticationFilter(
        StaffAccessTokenAuthenticationPort { token -> StaffId(1).takeIf { token == "test-staff" } },
    )

    @Bean
    fun adminGatheringListClock(): Clock = Clock.fixed(TEST_TIME, ZoneOffset.UTC)

    @Bean
    fun thumbnails() = GatheringThumbnailUrls { "https://photos.test/$it" }

    @Bean
    fun adminGatheringListUseCase() = AdminGatheringList { criteria, limit ->
        check(criteria.generationId == 1L && criteria.query == "책" && criteria.asOf == TEST_TIME)
        val items = ((criteria.after?.id ?: 22L) - 1 downTo 1L).take(limit).map { id ->
            val reference = when (id) {
                21L -> "gathering/thumbnails/cover"
                20L -> "https://images.test/cover.png"
                else -> null
            }
            AdminGatheringListEntry(
                id, "책 $id", "모임장", 1, 4, GatheringState.RECRUITING, TEST_TIME, TEST_TIME.plusSeconds(60),
                thumbnailReference = reference,
            )
        }
        AdminGatheringListResult(items, 21, 0)
    }
}

private val TEST_TIME = Instant.parse("2026-12-17T00:00:00Z")
