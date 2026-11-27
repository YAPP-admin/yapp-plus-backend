package backend.yappplus.post

import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.post.application.UserPostCursor
import backend.yappplus.post.application.UserPostPage
import backend.yappplus.post.application.UserPostService
import backend.yappplus.post.application.UserPostAcknowledgementPort
import backend.yappplus.post.application.UserPostAcknowledgementService
import backend.yappplus.post.application.PostImageStoragePort
import backend.yappplus.post.application.PresignedPostImageDownload
import backend.yappplus.post.application.PresignedPostImageUpload
import backend.yappplus.post.application.InspectedPostImage
import backend.yappplus.post.application.UserPostDetailRecord
import java.time.Duration
import backend.yappplus.user.UserId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@WebMvcTest(controllers = [UserPostController::class])
@Import(UserPostControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserPostControllerTest @Autowired constructor(private val mockMvc: MockMvc) : FunSpec({
    test("유효한 사용자 토큰으로 빈 공지 목록과 건수를 조회한다") {
        mockMvc.perform(get("/api/posts").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalPostCount").value(0))
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.nextCursor").value(null as String?))
    }

    test("토큰이 없거나 무효하면 사용자 공지 목록을 차단한다") {
        mockMvc.perform(get("/api/posts"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(get("/api/posts").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
            .andExpect(status().isUnauthorized)
    }

    test("상세 하위 경로는 인증을 요구하고 존재하지 않는 글은 404를 반환한다") {
        mockMvc.perform(get("/api/posts/42"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(get("/api/posts/not-a-number"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/posts/42").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/posts/42").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
        mockMvc.perform(get("/api/posts/not-a-number").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
    }

    test("현재 읽을 수 있는 공지를 명시적으로 읽음 처리하면 204와 빈 본문을 반환한다") {
        mockMvc.perform(put("/api/posts/42/read").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNoContent)
            .andExpect { result -> result.response.contentAsString shouldBe "" }
            .andExpect { result -> result.response.contentType shouldBe null }
    }

    test("읽음 처리 경로의 인증과 잘못된 공지 ID를 구분한다") {
        mockMvc.perform(put("/api/posts/42/read"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(put("/api/posts/42/read").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(put("/api/posts/43/read").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
        mockMvc.perform(put("/api/posts/bad/read").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
    }

    test("등록되지 않은 앱 PUT도 미인증을 막고 인증 후에는 원래 404를 반환한다") {
        listOf("/api/posts/42/other", "/api/posts/42/read/extra").forEach { path ->
            mockMvc.perform(put(path)).andExpect(status().isUnauthorized)
            mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
                .andExpect(status().isNotFound)
        }
    }

    test("잘못된 유형과 cursor는 각각 구분되는 400 오류를 반환한다") {
        mockMvc.perform(get("/api/posts?type=OTHER").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
        mockMvc.perform(get("/api/posts?cursor=broken").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_POST_CURSOR"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class UserPostControllerTestConfiguration {
    @Bean
    fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC)

    @Bean
    fun accessTokenAuthenticationPort(): AccessTokenAuthenticationPort = AccessTokenAuthenticationPort { token, _ ->
        UserId(7).takeIf { token == "valid-token" }
    }

    @Bean
    fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock): UserAuthenticationFilter =
        UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })

    @Bean
    fun userPostService(clock: Clock): UserPostService = UserPostService(object : UserPostAccessPort {
        override fun canRead(userId: Long, postId: Long) = false
        override fun findVisiblePage(userId: Long, type: PostCategoryCode?, cursor: UserPostCursor?, size: Int) =
            UserPostPage(emptyList(), 0)
        override fun findVisibleDetail(userId: Long, postId: Long): UserPostDetailRecord? = null
    }, object : PostImageStoragePort {
        override fun presignGet(imageKey: String, ttl: Duration) = PresignedPostImageDownload("", Instant.EPOCH)
        override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): PresignedPostImageUpload = error("unused")
        override fun inspect(imageKey: String): InspectedPostImage = error("unused")
        override fun readPrefix(imageKey: String, maximumBytes: Int): ByteArray = error("unused")
        override fun delete(imageKey: String) = Unit
    }, clock)

    @Bean
    fun userPostAcknowledgementService(): UserPostAcknowledgementService =
        UserPostAcknowledgementService(object : UserPostAcknowledgementPort {
            override fun acknowledge(userId: Long, postId: Long) = userId == 7L && postId == 42L
        })
}
