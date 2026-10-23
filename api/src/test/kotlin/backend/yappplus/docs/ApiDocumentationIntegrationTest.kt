package backend.yappplus.docs

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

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
internal class ApiDocumentationIntegrationTest @Autowired constructor(
    private val mockMvc: MockMvc,
) : FunSpec({
    val objectMapper = JsonMapper.builder().build()
    test("OpenAPI 문서는 모든 공개 API 경로를 제공한다") {
        val paths = listOf(
            "/api/auth/oidc/kakao/native-authentications",
            "/api/auth/oidc/apple/native-authentications",
            "/api/auth/oidc/kakao/authorization-requests",
            "/api/auth/oidc/apple/authorization-requests",
            "/api/auth/oidc/kakao/callback",
            "/api/auth/oidc/apple/callback",
            "/api/auth/oidc/mobile-handoffs",
            "/api/users",
            "/api/auth/session-renewals",
            "/api/auth/sessions/current",
            "/api/admin/auth/sessions",
            "/api/admin/auth/sessions/current",
            "/api/admin/membership-approvals",
            "/api/admin/membership-approvals/{memberId}",
            "/api/admin/membership-approvals/{memberId}/roster-candidates",
            "/api/admin/membership-approvals/{memberId}/approve",
            "/api/admin/membership-approvals/{memberId}/reject",
            "/api/admin/generations/{generationId}/sessions",
            "/api/admin/generations/{generationId}/sessions/{sessionId}",
            "/api/admin/generations/{generationId}/teams",
            "/api/admin/generations/{generationId}/teams/{teamId}",
            "/api/admin/generations/{generationId}/teams/{teamId}/members",
            "/api/admin/generations/{generationId}/team-member-candidates",
            "/api/admin/generations/{generationId}/post-images/presign",
            "/api/admin/generations/{generationId}/posts",
            "/api/admin/generations/{generationId}/posts/{postId}",
            "/api/admin/generations/{generationId}/posts/{postId}/recipients",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code/reissue",
            "/api/sessions/current-week",
            "/api/generations/current/sessions",
            "/api/attendance-reports",
            "/api/attendance-verifications",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close/cancel",
        )

        val result = mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.info.title").value("YAPP Plus API"))
            .andExpect(jsonPath("$.paths.length()").value(paths.size))
            .andReturn()

        val document = result.response.contentAsString
        paths.forEach { path ->
            check(document.contains("\"$path\"")) { "OpenAPI path가 누락되었습니다: $path" }
        }
    }

    test("OpenAPI 문서는 정상 응답과 예외 응답 상태를 제공한다") {
        val result = mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/kakao/callback'].get.responses['302']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/sessions/current'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals/{memberId}/approve'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals/{memberId}/reject'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].post.responses['201']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].post.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].delete.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions'].post.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions/current'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/teams'].post.responses['201']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/generations/current/sessions'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/generations/current/sessions'].get.responses['404']").exists())
            .andExpect(jsonPath("$.components.schemas.CurrentWeekSessionResponse.properties.session").exists())
            .andExpect(jsonPath("$.components.schemas.CurrentGenerationSessionItemResponse.properties.location").exists())
            .andExpect(jsonPath("$.components.securitySchemes.userBearerAuth").exists())
            .andExpect(jsonPath("$.components.securitySchemes.staffBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].get.security[0].staffBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.security[0].userBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/staff']").doesNotExist())
            .andExpect(
                jsonPath(
                    "$.paths['/api/auth/oidc/apple/callback'].post.requestBody.content" +
                        "['application/x-www-form-urlencoded']",
                ).exists(),
            )
            .andExpect(jsonPath("$.components.schemas.AppleBrowserCallbackRequest.properties.id_token").exists())
            .andExpect(jsonPath("$.components.schemas.MemberDetailResponse.properties.memberships").exists())
            .andExpect(jsonPath("$.components.schemas.MemberDetailResponse.properties.position").doesNotExist())
            .andExpect(jsonPath("$.components.schemas.MemberDetailResponse.properties.generationIds").doesNotExist())
            .andExpect(jsonPath("$.components.schemas.MemberMembershipResponse.properties.generationId").exists())
            .andExpect(jsonPath("$.components.schemas.MemberMembershipResponse.properties.position").exists())
            .andReturn()

        val document = objectMapper.readTree(result.response.contentAsString)
        val successSchema = document.at(
            "/paths/~1api~1generations~1current~1sessions/get/responses/200/content/application~1json/schema",
        )
        check(successSchema.path("\$ref").asText().endsWith("/CurrentGenerationSessionsResponse")) {
            "현재 기수 전체 일정 200 응답 schema가 누락되었습니다."
        }
        val itemSchema = document.at("/components/schemas/CurrentGenerationSessionItemResponse")
        val locationTypes = itemSchema.at("/properties/location/type").map { it.asText() }
        check("null" in locationTypes) { "TEAM 세션의 nullable location 계약이 OpenAPI에 반영되지 않았습니다." }
        val sessionTypeValues = itemSchema.at("/properties/type/enum").map { it.asText() }
        check(sessionTypeValues == listOf("REGULAR", "TEAM")) {
            "SessionType OpenAPI enum이 REGULAR/TEAM과 일치하지 않습니다: $sessionTypeValues"
        }
    }

    test("Swagger UI 진입 경로는 UI 페이지로 리다이렉트한다") {
        mockMvc.perform(get("/swagger-ui.html"))
            .andExpect(status().is3xxRedirection)
    }

    test("Swagger UI 정적 자산은 이전 캐시의 조건부 요청에도 새 본문을 제공한다") {
        listOf("index.html", "swagger-ui-bundle.js", "swagger-ui-standalone-preset.js").forEach { filename ->
            mockMvc.perform(
                get("/swagger-ui/$filename")
                    .header(HttpHeaders.IF_MODIFIED_SINCE, "Fri, 1 Feb 1980 00:00:00 GMT")
                    .header(HttpHeaders.IF_NONE_MATCH, "old-swagger-asset"),
            )
                .andExpect(status().isOk)
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        }
    }

    test("Swagger UI 페이지는 손상된 이전 JavaScript 캐시와 다른 URL을 사용한다") {
        val html = mockMvc.perform(get("/swagger-ui/index.html"))
            .andExpect(status().isOk)
            .andReturn().response.contentAsString

        check(html.contains("swagger-ui-bundle.js?v=binary-encoding-1"))
        check(html.contains("swagger-ui-standalone-preset.js?v=binary-encoding-1"))
    }
})
