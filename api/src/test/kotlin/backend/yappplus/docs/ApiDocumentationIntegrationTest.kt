package backend.yappplus.docs

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.post.AdminPostRecipientResponse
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
        "yappplus.oidc.apple.notification-enabled=true",
        "yappplus.oidc.apple.enabled=true",
        "yappplus.oidc.apple.browser-enabled=false",
        "yappplus.oidc.apple.revoke-scheduling-configured=true",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class ApiDocumentationIntegrationTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val responseMapper: tools.jackson.databind.ObjectMapper,
) : FunSpec({
    val objectMapper = JsonMapper.builder().build()

    test("번개 사진 참조는 생성할 때 필수이며 수정할 때 생략하거나 null을 보낼 수 있다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas = document.at("/components/schemas")
        val create = schemas.path("CreateImpromptuRequest")
        val edit = schemas.path("EditImpromptuRequest")
        check(create.path("required").any { it.asText() == "thumbnailReference" })
        check(edit.path("required").none { it.asText() == "thumbnailReference" })
        val types = edit.at("/properties/thumbnailReference/type")
        check(types.isArray && types.all { it.isTextual } && types.map { it.asText() }.toSet() == setOf("string", "null")) {
            "번개 수정 사진 참조의 OpenAPI 타입이 올바르지 않습니다. $types"
        }
        val request = document.at("/paths/~1api~1impromptus~1{impromptuId}/put/requestBody/content/application~1json/schema")
        check(request.path("\$ref").asText() == "#/components/schemas/EditImpromptuRequest")
    }

    test("뒤풀이와 정산 조회 및 본인 프로필은 항상 반환하는 필드를 OpenAPI에 필수로 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas = document.path("components").path("schemas")
        val requiredFields = mapOf(
            "AppAfterpartyListItemResponse" to setOf("afterpartyId", "title", "startsAt", "settlementOpen"),
            "AppAfterpartyDetailResponse" to setOf("settlementOpen"),
            "SettlementListItemResponse" to setOf("settlementId", "creatorUserId", "myAmount"),
            "SettlementDetailResponse" to setOf("myAmount"),
            "SettlementSummaryResponse" to setOf("debtorCount", "paidCount"),
            "UserProfileResponse" to setOf("userId"),
        )
        val missingFields = requiredFields.mapValues { (schema, fields) ->
            fields - schemas.path(schema).path("required").map { it.asText() }.toSet()
        }.filterValues { it.isNotEmpty() }
        check(missingFields.isEmpty()) { "OpenAPI required 누락: $missingFields" }

        for (schema in listOf("AppAfterpartyListItemResponse", "AppAfterpartyDetailResponse")) {
            check(schemas.path(schema).at("/properties/settlementOpen/type").asText() == "boolean")
        }

        for (schema in listOf("SettlementListItemResponse", "SettlementDetailResponse")) {
            val amount = schemas.path(schema).path("properties").path("myAmount")
            val description = amount.path("description").asText()
            check(description.contains("정산자는 0") && description.contains("perPersonAmount"))
            check(!amount.path("nullable").asBoolean() && "null" !in amount.path("type").map { it.asText() })
        }
    }

    test("과제 공지 생성 직군은 ALL을 제공하며 기본 전체 선택은 필수가 아니다") {
        val document = responseMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas = document.path("components").path("schemas")
        val positions = schemas.path("PostAudienceRequest").path("properties").path("positions")
        val items = positions.path("items")
        val values = if (items.has("$" + "ref")) schemas.path(items.path("$" + "ref").asText().substringAfterLast('/')).path("enum") else items.path("enum")
        org.junit.jupiter.api.Assertions.assertEquals(
            setOf("ALL", "PM", "DESIGN", "ANDROID", "IOS", "WEB", "MOBILE", "SERVER", "AI_NATIVE"), values.iterator().asSequence().map { it.asText() }.toSet(),
        )
        org.junit.jupiter.api.Assertions.assertFalse(schemas.path("PostAudienceRequest").path("required").iterator().asSequence().any { it.asText() == "positions" })
        org.junit.jupiter.api.Assertions.assertTrue(positions.path("description").asText().contains("빈 배열"))
    }
    test("최소 빌드 조회의 공개 인증 범위와 응답을 OpenAPI에 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/app-versions/minimum").path("get")
        check(operation.path("security").size() == 0)
        val platform = operation.path("parameters").single { it.path("name").asText() == "platform" }
        check(platform.path("required").asBoolean())
        check(platform.path("schema").path("enum").map { it.asText() } == listOf("android", "ios"))
        val build = document.at("/components/schemas/MinimumBuildVersionResponse/properties/minimumBuildVersion")
        check(build.path("format").asText() == "int64")
        listOf("200", "400", "503").forEach { status ->
            check(operation.at("/responses/$status/headers/Cache-Control").isObject)
        }
    }

    test("인증 필터 오류의 조건부 CORS 헤더 계약을 제공한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        fun verify(path: String, errors: List<String>) {
            val responses = document.path("paths").path(path).path("get").path("responses")
            errors.forEach { code ->
                val headers = responses.path(code).path("headers")
                check(headers.has(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                check(headers.has(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
            }
        }
        verify("/api/admin/generations", listOf("401"))
        verify("/api/admin/generations/{generationId}", listOf("401"))
        verify("/api/generations", listOf("401", "403", "503"))
    }

    test("OpenAPI 문서는 모든 공개 API 경로를 제공한다") {
        val paths = listOf(
            "/api/auth/oidc/kakao/native-authentications",
            "/api/auth/oidc/google/native-authentications",
            "/api/auth/oidc/apple/native-authentications",
            "/api/auth/oidc/kakao/authorization-requests",
            "/api/auth/oidc/google/authorization-requests",
            "/api/auth/oidc/apple/authorization-requests",
            "/api/auth/oidc/kakao/callback",
            "/api/auth/oidc/google/callback",
            "/api/auth/oidc/apple/callback",
            "/api/auth/oidc/apple/notifications",
            "/api/auth/oidc/mobile-handoffs",
            "/api/admin/generations/{generationId}/afterparties/recipient-count",
            "/api/admin/generations/{generationId}/afterparties",
            "/api/admin/afterparties/{afterpartyId}",
            "/api/admin/afterparties/{afterpartyId}/team-responses",
            "/api/admin/afterparties/{afterpartyId}/recipients",
            "/api/admin/afterparties/{afterpartyId}/recipients/{recipientId}/response",
            "/api/afterparties",
            "/api/afterparties/{afterpartyId}",
            "/api/afterparties/{afterpartyId}/attendees",
            "/api/afterparties/{afterpartyId}/response",
            "/api/afterparties/{afterpartyId}/settlement-participants",
            "/api/afterparties/{afterpartyId}/settlement-images/presign",
            "/api/afterparties/{afterpartyId}/settlements",
            "/api/afterparties/{afterpartyId}/settlements/{settlementId}",
            "/api/afterparties/{afterpartyId}/settlements/{settlementId}/edit",
            "/api/afterparties/{afterpartyId}/settlements/{settlementId}/payment",
            "/api/afterparties/{afterpartyId}/settlements/{settlementId}/summary",
            "/api/afterparties/{afterpartyId}/settlements/{settlementId}/recipients",
            "/api/gatherings",
            "/api/gatherings/{gatheringId}/activity",
            "/api/gatherings/{gatheringId}/posts",
            "/api/gatherings/{gatheringId}/post-photo-uploads",
            "/api/gatherings/{gatheringId}/posts/{postId}",
            "/api/gatherings/{gatheringId}/posts/{postId}/photo-uploads",
            "/api/gatherings/{gatheringId}/posts/{postId}/likes/me",
            "/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}",
            "/api/gatherings/{gatheringId}/participants",
            "/api/admin/gatherings",
            "/api/admin/impromptus",
            "/api/admin/impromptus/{impromptuId}",
            "/api/admin/impromptus/{impromptuId}/hide",
            "/api/admin/gatherings/thumbnail-images/presign",
            "/api/admin/gatherings/{gatheringId}",
            "/api/admin/gatherings/{gatheringId}/end",
            "/api/admin/gatherings/{gatheringId}/members/{userId}",
            "/api/admin/gatherings/{gatheringId}/members",
            "/api/admin/gatherings/{gatheringId}/certification-status",
            "/api/gatherings/{gatheringId}/posts/{postId}/comments",
            "/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}",
            "/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}/posts",

            "/api/users",
            "/api/users/me",
            "/api/users/me/notification-devices/{installationId}",
            "/api/users/me/notifications",
            "/api/admin/notifications",
            "/api/admin/notifications/{notificationId}/cancel",
            "/api/auth/session-renewals",
            "/api/auth/sessions/current",
            "/api/admin/auth/sessions",
            "/api/admin/auth/sessions/current",
            "/api/admin/membership-approvals",
            "/api/admin/membership-approvals/{memberId}",
            "/api/admin/users/{userId}/retained-history",
            "/api/admin/membership-approvals/{memberId}/roster-candidates",
            "/api/admin/membership-approvals/{memberId}/approve",
            "/api/admin/membership-approvals/{memberId}/reject",
            "/api/admin/generations",
            "/api/admin/generations/{generationId}",
            "/api/admin/generations/{generationId}/roster-registrations",
            "/api/admin/generations/{generationId}/roster-entries",
            "/api/admin/generations/{generationId}/members",
            "/api/admin/generations/{generationId}/members/{memberId}",
            "/api/admin/generations/{generationId}/member-team-options",
            "/api/admin/generations/{generationId}/attendance-statistics",
            "/api/admin/generations/{generationId}/memberships/{membershipId}/attendance-statistics",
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
            "/api/posts",
            "/api/posts/{postId}",
            "/api/posts/{postId}/read",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code/reissue",
            "/api/sessions/current-week",
            "/api/sessions/{sessionId}/team-members",
            "/api/generations",
            "/api/app-versions/minimum",
            "/api/generations/current/sessions",
            "/api/generations/{generationId}/team-attendance-photos",
            "/api/attendance-history",
            "/api/attendance-reports",
            "/api/attendance-reports/current-week",
            "/api/attendance-reports/{reportId}",
            "/api/attendance-verifications",
            "/api/attendance-scores/me",
            "/api/sessions/current-week/team-attendance-photos",
            "/api/sessions/{sessionId}/team-attendance-photos/presign",
            "/api/sessions/{sessionId}/team-attendance-photos",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close/cancel",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos/{photoId}/decision",
            "/api/sessions/{sessionId}/team-attendance-photos/feed",
            "/api/impromptus",
            "/api/impromptus/{impromptuId}",
            "/api/impromptus/{impromptuId}/recruitment/close",
            "/api/impromptus/{impromptuId}/recruitment/reopen",
            "/api/impromptus/{impromptuId}/participants/me",
            "/api/impromptus/thumbnail-images/presign",
            "/api/impromptus/{impromptuId}/record-photos/presign",
            "/api/impromptus/{impromptuId}/records",
            "/api/impromptus/{id}/participants",
            "/api/impromptus/{id}/thumbnail-image",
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

    test("팀원 후보는 소모임 생성에 필요한 사용자 ID와 회원 분류를 반환한다") {
        val doc = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val candidate = doc.at("/components/schemas/TeamMemberCandidateResponse")
        check(candidate.path("properties").fieldNames().asSequence().toSet().containsAll(
            setOf("membershipId", "name", "position", "assigned", "currentTeam", "userId", "memberCategory"),
        ))
        val category = candidate.at("/properties/memberCategory")
        fun enumValues(node: com.fasterxml.jackson.databind.JsonNode): Set<String> {
            val reference = node.path("\$ref").asText()
            val schema = if (reference.startsWith("#/")) doc.at(reference.removePrefix("#")) else node
            return schema.path("enum").filter { it.isTextual }.map { it.asText() }.toSet() +
                listOf("oneOf", "anyOf", "allOf").flatMap { key -> schema.path(key).flatMap { enumValues(it) } }
        }
        val categories = enumValues(category)
        check(categories == setOf("PLAYER", "ACTIVE_STAFF", "FORMER_STAFF", "OB", "COMPLETED_MEMBER")) { "$category $categories" }
    }

    test("소모임 생성과 멤버 추가의 Staff 인증 및 인증 현황의 참여 대상 계약을 제공한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val paths = document.path("paths")
        val create = paths.path("/api/admin/gatherings").path("post")
        val add = paths.path("/api/admin/gatherings/{gatheringId}/members/{userId}").path("put")
        check(create.path("security").any { it.has("staffBearerAuth") })
        check(add.path("security").any { it.has("staffBearerAuth") })
        check(create.path("requestBody").path("required").asBoolean())
        check(create.path("responses").has("201"))
        check(add.path("responses").has("204"))
        val certification = document.path("components").path("schemas").path("AdminGatheringCertificationResponse")
        check(certification.path("required").any { it.asText() == "participationTarget" })
    }

    test("관리자 전체 기수 목록의 STAFF 인증과 필수 응답 오류 계약을 OpenAPI에 반영한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/generations").path("get")
        check(operation.path("security").any { it.has("staffBearerAuth") })
        check(operation.at("/responses/200/content/application~1json/schema/${'$'}ref").asText() ==
            "#/components/schemas/AdminGenerationListResponse")
        check(operation.at("/responses/401/description").asText() == "STAFF_AUTHENTICATION_FAILED")
        check(operation.at("/responses/500/description").asText() == "GENERATION_QUERY_FAILED")
        check("기수 번호" in operation.path("description").asText())
        val schemas = document.path("components").path("schemas")
        check("generations" in schemas.path("AdminGenerationListResponse").path("required").map { it.asText() })
        val detail = document.at("/paths/~1api~1admin~1generations~1{generationId}/get")
        check(detail.path("security").any { it.has("staffBearerAuth") })
        check(detail.at("/responses/404/description").asText() == "GENERATION_NOT_FOUND")
        val fields = schemas.at("/AdminGenerationDetailResponse/properties")
        check(fields.at("/activityStartDate/format").asText() == "date")
        check(fields.at("/activityEndDate/format").asText() == "date")
        check(fields.at("/current/type").asText() == "boolean")
        val item = schemas.path("AdminGenerationListItemResponse")
        listOf("generationId", "generationNumber", "generationName").forEach { field ->
            check(field in item.path("required").map { it.asText() })
            check(!item.path("properties").path(field).toString().contains("\"null\""))
        }
        check("GENERATION_QUERY_FAILED" in schemas.path("ErrorResponse").at("/properties/code/enum").map { it.asText() })
    }

    test("앱 전체 기수 목록의 사용자 인증과 오류 응답을 OpenAPI에 반영한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/generations").path("get")
        check(operation.path("security").any { it.has("userBearerAuth") })
        check(operation.at("/responses/200/content/application~1json/schema/${'$'}ref").asText() ==
            "#/components/schemas/UserGenerationListResponse")
        mapOf(
            "401" to "AUTHENTICATION_FAILED",
            "403" to "MEMBER_APPROVAL_REQUIRED",
            "500" to "GENERATION_QUERY_FAILED",
            "503" to "MEMBER_APPROVAL_CHECK_UNAVAILABLE",
        ).forEach { (status, code) ->
            check(operation.at("/responses/$status/description").asText().contains(code))
            check(operation.at("/responses/$status/content/application~1json/schema/${'$'}ref").asText() ==
                "#/components/schemas/ErrorResponse")
        }
    }

    test("Apple native만 활성화하면 browser 시작과 callback은 503이며 redirect와 cookie가 없다") {
        mockMvc.perform(get("/api/auth/oidc/apple/authorization-requests").param("client", "WEB"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("APPLE_UNAVAILABLE"))
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        mockMvc.perform(post("/api/auth/oidc/apple/callback").param("code", "code").param("state", "state"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("APPLE_UNAVAILABLE"))
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
    }

    test("Apple browser OpenAPI는 비활성 503을 시작과 callback에 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        listOf(
            "/api/auth/oidc/apple/authorization-requests" to "get",
            "/api/auth/oidc/apple/callback" to "post",
            "/api/auth/oidc/mobile-handoffs" to "post",
        ).forEach { (path, method) ->
            check("APPLE_UNAVAILABLE" in document.path("paths").path(path).path(method).at("/responses/503/description").asText())
        }
    }

    test("Apple 오류 코드와 모든 영향 응답은 공통 OpenAPI 스키마에 포함된다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val codes = document.at("/components/schemas/ErrorResponse/properties/code/enum").map { it.asText() }.toSet()
        val appleCodes = setOf(
            "APPLE_REVOKE_PENDING", "APPLE_UNAVAILABLE", "APPLE_NOTIFICATION_INVALID",
            "APPLE_NOTIFICATION_UNAVAILABLE", "APPLE_NOTIFICATION_FAILED",
        )
        check(codes.containsAll(appleCodes)) { "ErrorResponse.code에서 Apple 코드 누락: ${appleCodes - codes}" }

        listOf(
            "/api/auth/oidc/apple/native-authentications" to "post",
            "/api/auth/oidc/apple/authorization-requests" to "get",
            "/api/auth/oidc/apple/callback" to "post",
            "/api/auth/oidc/mobile-handoffs" to "post",
            "/api/users" to "post",
        ).forEach { (path, method) ->
            val response = document.path("paths").path(path).path(method).at("/responses/503")
            check(response.at("/content/application~1json/schema/\$ref").asText() == "#/components/schemas/ErrorResponse")
            check("APPLE_UNAVAILABLE" in response.path("description").asText())
            if (path != "/api/auth/oidc/apple/authorization-requests") {
                check("APPLE_REVOKE_PENDING" in response.path("description").asText())
                check(response.path("headers").has("Retry-After")) { "$method $path: Retry-After 명세 누락" }
            }
        }
        listOf("400", "503", "500").forEach { status ->
            val response = document.path("paths").path("/api/auth/oidc/apple/notifications").path("post").path("responses").path(status)
            check(response.at("/content/application~1json/schema/\$ref").asText() == "#/components/schemas/ErrorResponse")
        }
    }

    test("현행 보고 보호와 보존 이력 원천을 OpenAPI에 명시하고 기존 응답을 유지한다") {
        val doc = JsonMapper.builder().build().readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val session = doc.path("paths").path("/api/admin/generations/{generationId}/sessions/{sessionId}")
        check(session.path("delete").path("description").asText().contains("현행 사전보고"))
        check(session.path("delete").path("responses").has("204"))
        check(session.path("delete").path("responses").path("409").path("description").asText().contains("SESSION_DELETE_CONFLICT"))
        check(session.path("put").path("description").asText().contains("현행 사전보고"))
        check(session.path("put").path("responses").has("204"))
        val history = doc.path("paths").path("/api/admin/users/{userId}/retained-history").path("get")
        check(history.path("description").asText().contains("ATTENDANCE_SUBMISSION"))
        check(history.at("/responses/200/content/application~1json/schema/\$ref").asText() == "#/components/schemas/RetainedHistoryPage")
    }

    test("어드민 번개 상세 조회의 인증과 응답을 OpenAPI에 노출한다") {
        val response = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
            .andReturn().response.contentAsString
        val doc = JsonMapper.builder().build().readTree(response)
        val operation = doc.path("paths").path("/api/admin/impromptus/{impromptuId}").path("get")
        check(!operation.has("requestBody"))
        check(operation.path("security").any { it.has("staffBearerAuth") })
        listOf("200", "400", "401", "404", "503").forEach { check(operation.path("responses").has(it)) }
        check(doc.at("/components/schemas/AdminImpromptuParticipantResponse/properties/isHost").isObject)
    }

    test("어드민 번개 숨김과 해제의 요청과 응답을 OpenAPI에 노출한다") {
        val response = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
            .andReturn().response.contentAsString
        val doc = JsonMapper.builder().build().readTree(response)
        val path = doc.path("paths").path("/api/admin/impromptus/{impromptuId}/hide")
        check(path.path("put").path("requestBody").path("required").asBoolean())
        check(doc.path("components").path("schemas").path("HideImpromptuRequest")
            .path("required").any { it.asText() == "reason" })
        check(!path.path("delete").has("requestBody"))
        for (method in listOf("put", "delete")) {
            val operation = path.path(method)
            check(operation.path("security").any { it.has("staffBearerAuth") })
            listOf("204", "400", "401", "404", "503").forEach { check(operation.path("responses").has(it)) }
        }
    }

    test("번개 참여 취소의 경로와 상태 코드를 OpenAPI에 노출한다") {
        val response = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
            .andReturn().response.contentAsString
        val paths = JsonMapper.builder().build().readTree(response).path("paths")
        val cancel = paths.path("/api/impromptus/{impromptuId}/participants/me").path("delete")
        check(!cancel.has("requestBody"))
        check(cancel.path("security").any { it.has("userBearerAuth") })
        listOf("204", "400", "401", "403", "404", "409", "503").forEach { check(cancel.path("responses").has(it)) }
    }

    test("새 알림 목적지와 PENDING 기기 관리만 허용하는 계약을 문서화한다") {
        val doc = JsonMapper.builder().build().readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val item = doc.path("components").path("schemas").path("UserNotificationListItemResponse")
        check(item.path("properties").path("impromptuId").path("format").asText() == "int64")
        val destination = item.path("properties").path("navigationTarget").toString()
        listOf("NOTIFICATION_LIST", "HOME", "POST_DETAIL", "SESSION_SCHEDULE", "SETTLEMENT", "AFTERPARTY_DETAIL", "IMPROMPTU_DETAIL").forEach { check(destination.contains(it)) }
        check(item.path("required").any { it.asText() == "navigationTarget" })
        val edit = doc.path("paths").path("/api/impromptus/{impromptuId}").path("put").path("responses")
        listOf("204", "400", "401", "403", "404", "409", "415", "503").forEach { check(edit.has(it)) }
        val devices = doc.path("paths").path("/api/users/me/notification-devices/{installationId}")
        listOf("put", "delete").forEach { method ->
            check(devices.path(method).path("description").asText().contains("APPROVED/PENDING"))
            check(devices.path(method).path("responses").path("403").path("description").asText().contains("MEMBER_APPROVAL_REQUIRED"))
            check(devices.path(method).path("responses").has("204"))
        }
    }

    test("팀 사진 사용자·운영진 경계는 각각 인증을 요구한다") {
        mockMvc.perform(post("/api/sessions/1/team-attendance-photos/presign"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(post("/api/sessions/1/team-attendance-photos"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(get("/api/admin/generations/1/sessions/1/team-attendance-photos"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
    }

    test("운영진 팀 사진 GET 문서는 목록 DTO와 인증·세션·DB·스토리지 오류를 보존한다") {
        val document = JsonMapper.builder().build().readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos").path("get")
        check(operation.at("/responses/200/content/application~1json/schema/\$ref").asText() == "#/components/schemas/TeamPhotoListResponse")
        listOf("401", "404", "503").forEach { code ->
            check(operation.path("responses").path(code).at("/content/application~1json/schema/\$ref").asText() == "#/components/schemas/ErrorResponse")
        }
        val unavailable = operation.at("/responses/503/description").asText()
        check(unavailable.contains("ATTENDANCE_UNAVAILABLE"))
        check(unavailable.contains("TEAM_PHOTO_STORAGE_FAILED"))
        check(operation.path("security").toString().contains("staffBearerAuth"))
    }

    test("TEAM 사진 두 POST의 OpenAPI 문서는 시작 정각 허용과 종료 직전 마감 및 기존 409 오류를 명시한다") {
        val doc = JsonMapper.builder().build().readTree(
            mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString,
        )
        listOf("/api/sessions/{sessionId}/team-attendance-photos/presign",
            "/api/sessions/{sessionId}/team-attendance-photos").forEach { path ->
            val operation = doc.path("paths").path(path).path("post")
            check(operation.path("description").asText().contains("시작 정각"))
            check(operation.path("description").asText().contains("종료 직전"))
            check(operation.path("responses").path("409").path("description").asText().contains("TEAM_PHOTO_UNAVAILABLE"))
        }
    }

    test("통합 탈퇴와 보존 사유 조회는 각각 사용자·운영진 인증을 요구한다") {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/users/me"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        mockMvc.perform(get("/api/admin/users/1/retained-history"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
    }

    test("OpenAPI 문서는 정상 응답과 예외 응답 상태를 제공한다") {
        val result = mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/users'].post.responses['500']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/kakao/callback'].get.responses['302']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/google/native-authentications'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/google/authorization-requests'].get.responses['302']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/google/callback'].get.responses['302']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/apple/notifications'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/apple/notifications'].post.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/oidc/apple/notifications'].post.responses['503']").exists())
            .andExpect(jsonPath("$.paths['/api/auth/sessions/current'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/users/me'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/users/me'].delete.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/users/{userId}/retained-history'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/users/{userId}/retained-history'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/users/{userId}/retained-history'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals/{memberId}/approve'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/membership-approvals/{memberId}/reject'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].post.responses['201']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].post.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].put.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].put.responses['409'].description").value("SESSION_UPDATE_CONFLICT|SESSION_DATE_CONFLICT"))
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/sessions/{sessionId}'].delete.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions'].post.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions'].post.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/auth/sessions/current'].delete.responses['204']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/notifications'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/notifications'].get.responses['400'].description").value("INVALID_NOTIFICATION_HISTORY_CURSOR"))
            .andExpect(jsonPath("$.paths['/api/admin/notifications'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/notifications'].get.security[0].staffBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/teams'].post.responses['201']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/members'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/members'].get.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/members/{memberId}'].put.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/member-team-options'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/generations/{generationId}/members'].get.security[0].staffBearerAuth").exists())
            .andExpect(jsonPath("$.components.schemas.AdminMemberUpdateRequest.required").isArray)
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/posts'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/posts'].get.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/posts'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/posts'].get.security[0].userBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.responses['400']").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.responses['503']").exists())
            .andExpect(jsonPath("$.paths['/api/posts/{postId}'].get.security[0].userBearerAuth").exists())
            .andExpect(jsonPath("$.components.schemas.UserPostDetailResponse.properties.assignment").exists())
            .andExpect(jsonPath("$.components.schemas.UserPostAssignmentResponse.required").isArray)
            .andExpect(jsonPath("$.components.schemas.UserPostImageResponse.properties.readUrlExpiresAt").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/sessions/current-week'].get.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/generations/current/sessions'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/generations/current/sessions'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['200']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['401']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['403']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['409']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.responses['500']").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-scores/me'].get.security[0].userBearerAuth").exists())
            .andExpect(jsonPath("$.paths['/api/attendance-reports'].post.responses['409'].description").value("ATTENDANCE_REPORT_UNAVAILABLE|ATTENDANCE_REPORT_SESSION_CONFLICT|ATTENDANCE_REPORT_SESSION_CHANGED|ATTENDANCE_REPORT_ALREADY_EXISTS"))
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
        check(itemSchema.at("/properties/endDate/format").asText() == "date")
        check(itemSchema.path("required").any { it.asText() == "endDate" })
        val locationTypes = itemSchema.at("/properties/location/type").map { it.asText() }
        check("null" in locationTypes) { "TEAM 세션의 nullable location 계약이 OpenAPI에 반영되지 않았습니다." }
        val sessionTypeValues = itemSchema.at("/properties/type/enum").map { it.asText() }
        check(sessionTypeValues == listOf("REGULAR", "TEAM")) {
            "SessionType OpenAPI enum이 REGULAR/TEAM과 일치하지 않습니다: $sessionTypeValues"
        }
    }

    test("반려 사유 원본 DTO는 필수 문자열이며 정규화 후 길이와 고정 오류를 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val request = document.path("components").path("schemas").path("RejectMemberRequest")
        check("reason" in request.path("required").map { it.asText() })
        val reason = request.path("properties").path("reason")
        val types = reason.path("type")
        check(types.asText() == "string" || types.isArray && types.map { it.asText() } == listOf("string"))
        check(reason.path("minLength").asInt() == 1)
        check(!reason.has("maxLength")) { "정규화 후 제한을 원문 maxLength로 잘못 표현하면 안 됩니다." }
        check("2,000 Unicode 코드포인트" in reason.path("description").asText())
        val operation = document.path("paths").path("/api/admin/membership-approvals/{memberId}/reject").path("post")
        listOf("200", "400", "401", "404", "409").forEach { check(operation.path("responses").has(it)) }
        check(operation.at("/responses/400/description").asText() == "INVALID_MEMBER_REQUEST")
        listOf("반려 사유를 입력해 주세요.", "반려 사유는 2,000자 이하로 입력해 주세요.", "반려 사유는 문자열로 입력해 주세요.",
            "반려 사유에 허용되지 않는 문자가 포함되어 있습니다.", "요청 형식을 확인해 주세요.").forEach {
            check(it in operation.path("description").asText())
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
    test("클라이언트 생성용 OpenAPI의 세션 참조와 출석 경로 인자가 일치한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schemas = document.path("components").path("schemas")
        check(schemas.has("AuthSessionResponse") && schemas.has("AdminSessionResponse"))
        check(!schemas.has("SessionResponse"))
        check(schemas.path("SessionListResponse").at("/properties/sessions/items/\$ref").asText() == "#/components/schemas/AdminSessionResponse")
        check(schemas.path("AuthenticationResponse").at("/properties/session/oneOf/0/\$ref").asText() == "#/components/schemas/AuthSessionResponse")

        listOf(
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close" to "post",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close/cancel" to "post",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}" to "patch",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge" to "patch",
        ).forEach { (path, method) ->
            val parameters = document.path("paths").path(path).path(method).path("parameters")
            check(parameters.any { it.path("in").asText() == "path" && it.path("name").asText() == "generationId" && it.path("required").asBoolean() }) {
                "$method $path 에 필수 generationId path parameter가 없습니다."
            }
        }
    }

    test("회원 출결 상세 OpenAPI는 Staff 권한·커서·nullable 요약·사건과 정확한 오류 코드를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
            .andReturn().response.contentAsString)
        val operation = document.path("paths")
            .path("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}").path("get")
        check(operation.path("security").any { it.has("staffBearerAuth") })
        check(operation.path("parameters").any { it.path("name").asText() == "cursor" &&
            it.path("schema").path("maxLength").asInt() == 512 })
        mapOf("400" to "INVALID_ATTENDANCE_DETAIL_CURSOR|INVALID_ATTENDANCE_REQUEST", "401" to "STAFF_AUTHENTICATION_FAILED",
            "404" to "ATTENDANCE_DETAIL_NOT_FOUND", "503" to "ATTENDANCE_UNAVAILABLE").forEach { (status, code) ->
            val response = operation.path("responses").path(status)
            check(response.path("description").asText() == code)
            check(response.at("/content/application~1json/schema/\$ref").asText() == "#/components/schemas/ErrorResponse")
        }
        val schemas = document.path("components").path("schemas")
        val codes = schemas.at("/ErrorResponse/properties/code/enum").map { it.asText() }.toSet()
        check(codes.containsAll(setOf("INVALID_ATTENDANCE_DETAIL_CURSOR", "ATTENDANCE_DETAIL_NOT_FOUND")))
        val summary = schemas.path("AdminAttendanceDetailSummaryResponse")
        check(summary.path("required").map { it.asText() }.containsAll(listOf("latestReport", "rawAttendanceStatus", "badgeDistributed", "badgeDistributedAt")))
        val events = schemas.path("AdminAttendanceDetailEventResponse")
        check(events.path("required").map { it.asText() }.containsAll(listOf("eventId", "type", "occurredAt", "legacy")))
        var eventType = events.path("properties").path("type")
        if (eventType.has("\$ref")) eventType = document.at(eventType.path("\$ref").asText().removePrefix("#"))
        check(eventType.path("enum").map { it.asText() }.containsAll(
            listOf("REPORT_SUBMITTED", "APP_CHECK_IN", "CODE_CHECK_IN", "BADGE_DISTRIBUTED", "BADGE_CANCELLED", "STAFF_CORRECTION", "TEAM_PHOTO_DECISION")))
        fun enumValues(schema: com.fasterxml.jackson.databind.JsonNode): Set<String> {
            val direct = schema.path("enum").map { it.asText() }.toSet()
            if (direct.isNotEmpty()) return direct
            val ref = schema.path("\$ref").asText()
            if (ref.isNotEmpty()) return document.at(ref.removePrefix("#")).path("enum").map { it.asText() }.toSet()
            return schema.path("oneOf").flatMap { enumValues(it) }.toSet()
        }
        check(enumValues(schemas.path("AdminAttendanceDetailLatestReportResponse").at("/properties/type")) ==
            setOf("LATE", "EARLY_LEAVE", "ABSENT"))
        check(enumValues(events.at("/properties/reportType")) == setOf("LATE", "EARLY_LEAVE", "ABSENT"))
        check(enumValues(events.at("/properties/photoDecision")) == setOf("APPROVED", "REJECTED"))
        listOf(
            "/api/attendance-reports" to "post",
            "/api/attendance-reports/{reportId}" to "put",
            "/api/attendance-verifications" to "post",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}" to "patch",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge" to "patch",
            "/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos/{photoId}/decision" to "post",
        ).forEach { (path, method) ->
            val description = document.path("paths").path(path).path(method).at("/responses/503/description").asText()
            if (path.startsWith("/api/admin/")) check(description == "ATTENDANCE_UNAVAILABLE") else {
                check(description.contains("ATTENDANCE_UNAVAILABLE"))
                check(description.contains("MEMBER_APPROVAL_CHECK_UNAVAILABLE"))
            }
        }
    }

    test("공지 본문은 기존 문자열 필드로 일반 TEXT를 제공하고 이미지 배열의 하단 순서를 명시한다") {
        val document=objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas=document.path("components").path("schemas")
        listOf("CreateAdminPostRequest","UpdateAdminPostRequest","AdminPostDetailResponse","UserPostDetailResponse").forEach { name ->
            val field=schemas.path(name).path("properties").path("contentMarkdown")
            check(field.path("type").asText()=="string")
            check(field.path("description").asText().contains("일반 텍스트"))
            check(field.path("description").asText().contains("해석하지 않는다"))
            check("contentMarkdown" in schemas.path(name).path("required").map { it.asText() })
        }
        listOf("CreateAdminPostRequest","UpdateAdminPostRequest").forEach { name ->
            val images=schemas.path(name).path("properties").path("imageKeys")
            check(images.path("type").asText()=="array")
            check(images.path("maxItems").asInt()==20)
            check(images.path("uniqueItems").asBoolean())
            check(images.path("description").asText().contains("배열 순서"))
        }
        listOf("AdminPostDetailResponse","UserPostDetailResponse").forEach { name ->
            check(schemas.path(name).path("properties").path("images").path("description").asText().contains("본문 최하단"))
        }
        listOf("PostImageResponse","UserPostImageResponse").forEach { name ->
            check(schemas.path(name).path("properties").path("displayOrder").path("description").asText().contains("0 기반"))
        }
    }

    test("운영진 공지 목록·상세·수정의 정상 DTO와 안전한 조회 오류가 OpenAPI에 공존한다") {
        val document=objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas=document.path("components").path("schemas")
        check(schemas.path("ErrorResponse").path("properties").path("code").path("enum").map { it.asText() }
            .containsAll(listOf("POST_QUERY_UNAVAILABLE","POST_QUERY_FAILED")))
        listOf(Triple("/api/admin/generations/{generationId}/posts","get","AdminPostListResponse"),
            Triple("/api/admin/generations/{generationId}/posts/{postId}","get","AdminPostDetailResponse"),
            Triple("/api/admin/generations/{generationId}/posts/{postId}","patch","AdminPostDetailResponse")).forEach { (path,method,model) ->
            val operation=document.path("paths").path(path).path(method)
            check(operation.path("responses").path("200").path("content").path("application/json").path("schema").path("\$ref").asText()=="#/components/schemas/$model")
            check(operation.path("responses").path("500").path("description").asText().contains("POST_QUERY_FAILED"))
            check(operation.path("responses").path("503").path("description").asText().contains("POST_QUERY_UNAVAILABLE"))
            listOf("500","503").forEach { code ->
                check(operation.path("responses").path(code).path("content").path("application/json").path("schema").path("\$ref").asText()=="#/components/schemas/ErrorResponse")
            }
            check(!operation.path("responses").path("503").path("headers").has("Retry-After"))
        }
        check(document.path("paths").path("/api/admin/generations/{generationId}/posts/{postId}").path("patch")
            .path("responses").path("503").path("description").asText().contains("POST_IMAGE_STORAGE_FAILED"))
    }

    test("공지 읽음 처리 OpenAPI는 204 무본문과 인증·권한 오류를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/posts/{postId}/read").path("put")
        check(!operation.isMissingNode)
        check(operation.path("parameters").any { it.path("in").asText() == "path" && it.path("name").asText() == "postId" })
        check(!operation.has("requestBody"))
        check(!operation.path("responses").path("204").has("content"))
        check(operation.at("/responses/400/description").asText() == "INVALID_POST_REQUEST")
        check(operation.at("/responses/401/description").asText() == "AUTHENTICATION_FAILED")
        check(operation.at("/responses/404/description").asText() == "POST_NOT_FOUND")
    }

    test("알림 기기 OpenAPI는 기기 전용 검증·충돌 오류 코드를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val path = document.path("paths").path("/api/users/me/notification-devices/{installationId}")
        check(path.path("put").at("/responses/400/description").asText() == "INVALID_NOTIFICATION_DEVICE_REQUEST")
        check(path.path("put").at("/responses/409/description").asText() == "NOTIFICATION_DEVICE_CONFLICT")
        check(path.path("delete").at("/responses/400/description").asText() == "INVALID_NOTIFICATION_DEVICE_REQUEST")
    }

    test("관리자 공지 삭제 OpenAPI는 204 무본문과 인증·조회 오류를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/generations/{generationId}/posts/{postId}").path("delete")
        check(!operation.isMissingNode)
        check(operation.path("parameters").any { it.path("name").asText() == "generationId" && it.path("required").asBoolean() })
        check(operation.path("parameters").any { it.path("name").asText() == "postId" && it.path("required").asBoolean() })
        check(!operation.has("requestBody"))
        check(!operation.path("responses").path("204").has("content"))
        check(operation.at("/responses/400/description").asText() == "INVALID_POST_REQUEST")
        check(operation.at("/responses/401/description").asText() == "STAFF_AUTHENTICATION_FAILED")
        check(operation.at("/responses/404/description").asText() == "GENERATION_NOT_FOUND|POST_NOT_FOUND")
        check(operation.path("security").any { it.has("staffBearerAuth") })
    }

    test("오류 응답은 ErrorResponse를 사용하고 이전 Staff 권한 오류는 없다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        document.path("paths").fields().forEachRemaining { (path, pathItem) ->
            pathItem.fields().forEachRemaining { (method, operation) ->
                if (method in setOf("get", "post", "put", "patch", "delete")) {
                    operation.path("responses").fields().forEachRemaining { (statusCode, response) ->
                        if (statusCode.startsWith("4") || statusCode.startsWith("5")) {
                            val ref = response.at("/content/application~1json/schema/\$ref").asText()
                            val expected = if (method == "post" && path == "/api/admin/generations/{generationId}/roster-registrations" && statusCode == "422") {
                                "#/components/schemas/GenerationRosterRegistrationErrorResponse"
                            } else {
                                "#/components/schemas/ErrorResponse"
                            }
                            check(ref == expected) { "$method $path $statusCode: $ref" }
                        }
                    }
                    if (path.startsWith("/api/admin/") && !(method == "post" && path == "/api/admin/auth/sessions")) {
                        check(operation.at("/responses/401/description").asText() == "STAFF_AUTHENTICATION_FAILED")
                        check(!operation.path("responses").has("403")) { "$method $path 에 이전 Staff 권한 403이 남았습니다." }
                    }
                }
            }
        }
        val codes = document.at("/components/schemas/ErrorResponse/properties/code/enum").map { it.asText() }
        listOf("CURRENT_GENERATION_NOT_FOUND", "SESSION_DATE_CONFLICT", "SESSION_UPDATE_CONFLICT", "ATTENDANCE_REPORT_SESSION_CHANGED", "STAFF_AUTHENTICATION_FAILED", "MEMBER_CONFLICT", "POST_NOT_FOUND", "INVALID_NOTIFICATION_HISTORY_CURSOR")
            .forEach { check(it in codes) { "ErrorResponse.code에서 $it 누락" } }
    }

    test("명단 일괄 등록 OpenAPI는 네 역할과 행별 422 오류를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/generations/{generationId}/roster-registrations").path("post")
        check(!operation.isMissingNode)
        check(operation.at("/responses/201").isMissingNode.not())
        check(operation.at("/responses/401/description").asText() == "STAFF_AUTHENTICATION_FAILED")
        check(operation.at("/responses/422/description").asText() == "ROSTER_VALIDATION_FAILED")
        check(operation.at("/responses/422/content/application~1json/schema/\$ref").asText() == "#/components/schemas/GenerationRosterRegistrationErrorResponse")
        val roleValues = document.at("/components/schemas/GenerationRosterEntryRequest/properties/role/enum").map { it.asText() }
        check(roleValues == listOf("PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF")) {
            document.at("/components/schemas/GenerationRosterEntryRequest/properties/role").toString()
        }
        val approvalValues = document.at("/components/schemas/ApproveMemberRequest/properties/role/enum").map { it.asText() }
        check(approvalValues == roleValues)
    }

    test("사용 가능한 명단 조회 OpenAPI는 Staff 인증과 모든 오류를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/generations/{generationId}/roster-entries").path("get")
        check(!operation.isMissingNode)
        check(operation.at("/security/0/staffBearerAuth").isMissingNode.not())
        mapOf(
            "400" to "INVALID_ROSTER_LIST_REQUEST",
            "401" to "STAFF_AUTHENTICATION_FAILED",
            "404" to "GENERATION_NOT_FOUND",
            "500" to "ROSTER_QUERY_FAILED",
        ).forEach { (status, code) ->
            check(operation.path("responses").path(status).path("description").asText() == code)
            check(operation.at("/responses/$status/content/application~1json/schema/\$ref").asText() == "#/components/schemas/ErrorResponse")
        }
        check(operation.at("/responses/200/content/application~1json/schema/\$ref").asText() == "#/components/schemas/GenerationRosterListResponse")
        val entry = document.at("/components/schemas/GenerationRosterListEntryResponse/properties")
        check(entry.path("phoneNumber").path("description").asText() == "E.164 형식")
        check(entry.path("role").toString().contains("COMPLETED_MEMBER"))
        check(entry.path("role").toString().contains("STAFF"))
        check(entry.path("status").toString().contains("AVAILABLE"))
    }

    test("필수 필드와 nullable enum이 생성 타입에서 모순되지 않는다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schemas = document.path("components").path("schemas")
        check(schemas.path("RegisterUserRequest").path("required").map { it.asText() }.containsAll(listOf("name", "phoneNumber")))
        check("registrationToken" !in schemas.path("RegisterUserRequest").path("required").map { it.asText() })
        check("fieldErrors" !in schemas.path("ErrorResponse").path("required").map { it.asText() })
        check(schemas.path("ErrorResponse").path("properties").has("fieldErrors"))
        check(schemas.path("RegistrationFieldError").path("properties").has("field"))
        check(schemas.path("RegistrationFieldError").path("properties").has("code"))
        val registerRequestSchema = document.at("/paths/~1api~1users/post/requestBody/content/application~1json/schema/\$ref").asText()
        check(registerRequestSchema == "#/components/schemas/RegisterUserRequest") { "회원가입 요청의 공개 DTO 스키마가 변경되었습니다: $registerRequestSchema" }
        val registrationProperties = schemas.path("RegisterUserRequest").path("properties")
        check(!registrationProperties.has("generationId") && !registrationProperties.has("position") && !registrationProperties.has("role"))
        val registrationDescription = document.at("/paths/~1api~1users/post/description").asText()
        check(registrationDescription.contains("AVAILABLE 명단 자동 승인") && registrationDescription.contains("PENDING"))
        check("location" in schemas.path("CreateSessionRequest").path("required").map { it.asText() })
        check(schemas.path("StaffLoginRequest").path("required").map { it.asText() }.containsAll(listOf("loginId", "password")))
        check(schemas.path("SessionListResponse").path("required").map { it.asText() }.size == 5)

        schemas.fields().forEachRemaining { (schemaName, schema) ->
            schema.path("properties").fields().forEachRemaining { (fieldName, property) ->
                if (property.path("type").isArray && property.path("type").any { it.asText() == "null" }) {
                    check(!property.path("enum").isArray || property.path("enum").any { it.isNull }) {
                        "$schemaName.$fieldName: nullable type과 enum이 충돌합니다."
                    }
                }
            }
        }
        check(schemas.path("TeamMemberResponse").path("properties").path("position").path("oneOf").any { it.path("type").asText() == "null" })
    }

    test("세션 요약의 지각과 사전보고 인원을 필수 정수로 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schema = document.path("components").path("schemas").path("AttendanceSummaryResponse")
        listOf("lateCount", "reportCount").forEach { field ->
            check(field in schema.path("required").map { it.asText() })
            check(schema.path("properties").path(field).path("type").asText() == "integer")
            check(schema.path("properties").path(field).has("minimum"))
            check(schema.path("properties").path(field).path("minimum").asInt() == 0)
        }
        val statusDescription = schema.path("properties").path("status").path("description").asText()
        check("REGULAR" in statusDescription && "TEAM" in statusDescription)
    }

    test("본인 팀원 조회의 필수 isMe와 nullable 직군을 OpenAPI에 반영한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/sessions/{sessionId}/team-members").path("get")
        check(operation.path("security").any { it.has("userBearerAuth") })
        listOf("200", "401", "403", "404", "409", "503").forEach { check(operation.path("responses").has(it)) }
        val schemas = document.path("components").path("schemas")
        check(schemas.path("UserTeamMembersResponse").path("required").map { it.asText() }.containsAll(listOf("teamId", "teamName", "members")))
        val member = schemas.path("UserTeamMemberResponse")
        check(member.path("required").map { it.asText() }.containsAll(listOf("membershipId", "name", "position", "isMe")))
        check(member.path("properties").path("isMe").path("type").asText() == "boolean")
        check(!member.path("properties").has("me"))
    }

    test("사용자 팀 사진 조회의 권한 오류와 필수 사진 메타데이터를 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/sessions/{sessionId}/team-attendance-photos").path("get")
        check(operation.path("security").any { it.has("userBearerAuth") })
        listOf("200", "401", "403", "404", "409", "503").forEach { check(operation.path("responses").has(it)) }
        val schemas = document.path("components").path("schemas")
        check("photo" in schemas.path("UserTeamPhotoResponse").path("required").map { it.asText() })
        val photo = schemas.path("UserTeamPhotoDetailResponse")
        val required = photo.path("required").map { it.asText() }
        listOf("photoId", "teamId", "teamName", "status", "rejectionReason", "imageUrl", "imageUrlExpiresAt", "uploadedAt", "uploadedTime", "submittedAt", "uploader", "selectedMemberCount", "selectedMe").forEach { check(it in required) }
        check(photo.path("properties").path("status").path("enum").map { it.asText() }.toSet() == setOf("PENDING", "APPROVED", "REJECTED"))
        val rejectionReason = photo.path("properties").path("rejectionReason")
        check(rejectionReason.path("type").map { it.asText() }.toSet() == setOf("string", "null"))
        check(photo.path("properties").path("uploadedTime").path("example").asText() == "14:05")
    }

    test("이번 주 세션 종료 시각을 시작 시각과 같은 필수 문자열 형식으로 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schema = document.path("components").path("schemas").path("CurrentWeekSessionDetailResponse")
        check("endTime" in schema.path("required").map { it.asText() })
        val start = schema.path("properties").path("startTime")
        val end = schema.path("properties").path("endTime")
        check(end.path("type").asText() == "string")
        check(end.path("format") == start.path("format"))
        check(end.path("pattern") == start.path("pattern"))
        check(end.path("example").asText() == "18:00:00")
    }

    test("이번 주 세션 유형을 필수 REGULAR TEAM enum으로 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schema = document.path("components").path("schemas").path("CurrentWeekSessionDetailResponse")
        check("type" in schema.path("required").map { it.asText() })
        val type = schema.path("properties").path("type")
        check(type.path("type").asText() == "string")
        check(type.path("enum").map { it.asText() }.toSet() == setOf("REGULAR", "TEAM"))
    }

    test("홈 세션의 오늘 우선·미래 선택과 현재 달력 주 메타데이터를 문서화한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/sessions/current-week").path("get")
        val description = operation.path("description").asText()
        listOf("오늘", "진행 중", "예정", "종료", "미래", "ID", "자정").forEach { check(it in description) }
        val conflict = operation.path("responses").path("409").path("description").asText()
        check("ACTIVE_GENERATION_CONFLICT" in conflict)
        check("CURRENT_WEEK_SESSION_CONFLICT" !in conflict)
        val properties = document.path("components").path("schemas").path("CurrentWeekSessionResponse").path("properties")
        check("현재 KST 달력 주" in properties.path("weekStartDate").path("description").asText())
        check("다음 주 이후" in properties.path("weekEndDate").path("description").asText())
    }

    test("이번 주 세션 출석 UI enum과 TEAM 심사 조건을 OpenAPI에 제공한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schema = document.path("components").path("schemas").path("CurrentWeekSessionDetailResponse")
        check(schema.path("properties").path("attendanceStatus").path("enum").map { it.asText() }.toSet() ==
            setOf("NOT_ELIGIBLE", "NOT_OPEN", "AVAILABLE", "CHECKED_IN", "PENDING_APPROVAL", "ABSENT", "REJECTED"))
        val displayStatus = schema.path("properties").path("attendanceDisplayStatus").path("oneOf")
        check(displayStatus.single { it.path("enum").isArray }.path("enum").map { it.asText() }.toSet() ==
            setOf("UNDECIDED", "PRESENT", "LATE", "EARLY_LEAVE", "LATE_AND_EARLY_LEAVE", "ABSENT", "EXCUSED_ABSENCE"))
        check(displayStatus.any { it.path("type").asText() == "null" })
        val required = schema.path("required").map { it.asText() }
        check(required.containsAll(listOf("attendanceStatus", "attendanceDisplayStatus", "canSubmitTeamPhoto")))
        check("checkedInAt" !in schema.path("properties").fieldNames().asSequence().toList())
        check("CHECKED_IN" in document.path("paths").path("/api/sessions/current-week").path("get").path("description").asText())
        val description = document.path("paths").path("/api/sessions/current-week").path("get").path("description").asText()
        check("PENDING_APPROVAL" in description && "TEAM" in description && "선택" in description)
    }

    test("홈과 같은 보고 대상 및 시작 전 접수·마감 거절·결석 48시간 기준을 OpenAPI에 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val report = document.path("paths").path("/api/attendance-reports").path("post")
        val description = report.path("description").asText()
        listOf("GET /api/sessions/current-week", "진행 중·예정·종료", "세션 시작 시각보다 이전", "출석 미마감", "시작 정각", "48시간", "다음 세션으로 건너뛰지 않는다").forEach { check(it in description) }
        check("ATTENDANCE_REPORT_UNAVAILABLE" in report.path("responses").path("409").path("description").asText())
        check("ATTENDANCE_REPORT_NOT_ELIGIBLE" in report.path("responses").path("403").path("description").asText())
        check("ATTENDANCE_SESSION_NOT_FOUND" in report.path("responses").path("404").path("description").asText())
    }

    test("세션 생성과 수정의 전역 비활성 503 및 오류 코드를 OpenAPI에서 제거한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        listOf(
            "/api/admin/generations/{generationId}/sessions" to "post",
            "/api/admin/generations/{generationId}/sessions/{sessionId}" to "put",
        ).forEach { (path, method) ->
            check(!document.path("paths").path(path).path(method).path("responses").has("503"))
        }
        val codes = document.path("components").path("schemas").path("ErrorResponse")
            .path("properties").path("code").path("enum").map { it.asText() }
        check(codes.isNotEmpty())
        check("SESSION_MANAGEMENT_DISABLED" !in codes)
    }

    test("세션 장소 신규 필드의 요청 선택성과 응답 필수 nullable 계약을 OpenAPI에 반영한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schemas = document.path("components").path("schemas")
        val fields = listOf("roadAddress", "latitude", "longitude", "detailAddress")
        val request = schemas.path("CreateSessionRequest")
        fields.forEach { field ->
            check(request.path("properties").has(field)) { "세션 요청에 $field 누락" }
            check(field !in request.path("required").map { it.asText() }) { "$field 는 REGULAR 조건부 필수" }
            check(request.path("properties").path(field).toString().contains("null")) { "$field 요청 nullable 누락" }
        }
        listOf("AdminSessionResponse", "CurrentGenerationSessionItemResponse", "CurrentWeekSessionDetailResponse")
            .forEach { schemaName ->
                val schema = schemas.path(schemaName)
                fields.forEach { field ->
                    check(field in schema.path("required").map { it.asText() }) { "$schemaName.$field required 누락" }
                    check(schema.path("properties").path(field).toString().contains("null")) {
                        "$schemaName.$field nullable 누락"
                    }
                }
            }
        check(schemas.path("CreateSessionRequest").at("/properties/type/enum").map { it.asText() } ==
            listOf("REGULAR", "TEAM"))
    }

    test("회원가입 복구와 웹 콜백 쿠키 계약이 OpenAPI에 표시된다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val register = document.path("paths").path("/api/users").path("post")
        check("세션 저장" in register.path("description").asText())
        check("OIDC 로그인" in register.path("description").asText())
        check("세션 저장" in register.at("/responses/500/description").asText())
        check(register.path("responses").has("401"))
        listOf(
            "/api/auth/oidc/kakao/callback" to "get",
            "/api/auth/oidc/google/callback" to "get",
            "/api/auth/oidc/apple/callback" to "post",
        ).forEach { (path, method) ->
            val cookieDescription = document.path("paths").path(path).path(method)
                .at("/responses/302/headers/Set-Cookie/description").asText()
            check("registration cookie 만료" in cookieDescription) { "$method $path: $cookieDescription" }
            check("refresh cookie 발급" in cookieDescription) { "$method $path: $cookieDescription" }
        }
    }

    test("공지 수신자의 JSON read 필드는 OpenAPI에서도 필수이다") {
        listOf(true, false).forEach { read ->
            val response = AdminPostRecipientResponse(1, "수신자", null, null, read, Instant.EPOCH)
            val json = objectMapper.readTree(responseMapper.writeValueAsString(response))
            check(json.path("read").asBoolean() == read) { "실제 직렬화 결과: $json" }
            check(!json.has("isRead"))
        }

        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val schema = document.at("/components/schemas/AdminPostRecipientResponse")
        check(schema.path("properties").has("read"))
        check(!schema.path("properties").has("isRead"))
        check("read" in schema.path("required").map { it.asText() }) {
            "AdminPostRecipientResponse.read가 필수 응답 필드로 선언되지 않았습니다."
        }
    }

    test("어드민 출석 통계 OpenAPI는 두 조회와 사건별 감점 계약을 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val list = document.path("paths").path("/api/admin/generations/{generationId}/attendance-statistics").path("get")
        val detail = document.path("paths").path("/api/admin/generations/{generationId}/memberships/{membershipId}/attendance-statistics").path("get")
        check(list.path("responses").has("200") && detail.path("responses").has("200"))
        check(list.at("/responses/400/description").asText() == "INVALID_REQUEST")
        val positionParameter = list.path("parameters").firstOrNull { it.path("name").asText() == "position" }
            ?: error("출석 통계 직군 필터의 OpenAPI parameter가 누락되었습니다.")
        check(!positionParameter.path("required").asBoolean())
        check(positionParameter.at("/schema/enum").map { it.asText() }.toSet() ==
            setOf("PM", "DESIGN", "WEB", "MOBILE", "ANDROID", "IOS", "SERVER", "AI_NATIVE")) {
            "출석 통계 직군 필터의 OpenAPI enum이 실제 허용 값과 다릅니다: $positionParameter"
        }
        check(list.at("/responses/404/description").asText() == "GENERATION_NOT_FOUND")
        check(detail.at("/responses/404/description").asText() == "GENERATION_NOT_FOUND|MEMBERSHIP_NOT_FOUND")
        listOf(list, detail).forEach { operation ->
            check(operation.at("/responses/401/description").asText() == "STAFF_AUTHENTICATION_FAILED")
            check(operation.at("/responses/500/description").asText() == "ATTENDANCE_SCORE_INCONSISTENT")
            check(operation.at("/responses/503/description").asText() == "ATTENDANCE_UNAVAILABLE")
        }
        val schemas = document.path("components").path("schemas")
        check(schemas.path("AdminAttendanceStatisticsItemResponse").path("required").map { it.asText() }
            .containsAll(listOf("membershipId", "name", "generationNumber", "totalScore", "attendanceCount", "lateCount", "absentCount", "earlyLeaveCount")))
        check(schemas.path("AdminAttendanceDeductionResponse").path("required").map { it.asText() }
            .containsAll(listOf("sessionId", "sessionName", "status", "delta", "checkedInAt", "earlyLeaveAt")))
    }
    test("사용자 알림 목록 OpenAPI의 인증·날짜·오류 코드가 공개 계약과 일치한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/users/me/notifications").path("get")
        check(operation.path("security").toString().contains("userBearerAuth"))
        check(operation.at("/responses/400/description").asText() == "INVALID_USER_NOTIFICATION_CURSOR")
        check(operation.at("/responses/401/description").asText() == "AUTHENTICATION_FAILED")
        check(operation.at("/responses/503/description").asText().contains("NOTIFICATION_UNAVAILABLE"))
        check(operation.at("/responses/503/description").asText().contains("MEMBER_APPROVAL_CHECK_UNAVAILABLE"))
        val schemas = document.path("components").path("schemas")
        check(schemas.path("ErrorResponse").path("properties").path("code").path("enum")
            .map { it.asText() }.contains("INVALID_USER_NOTIFICATION_CURSOR"))
        val item = schemas.path("UserNotificationListItemResponse")
        check(item.path("required").map { it.asText() }.containsAll(listOf("id", "content", "sentDate", "type", "postId")))
        check(item.at("/properties/sentDate/format").asText() == "date")
        check(item.at("/properties/type/enum").map { it.asText() }.toSet() ==
            setOf("GENERAL", "POST", "SESSION_REMINDER", "SETTLEMENT", "IMPROMPTU_SCHEDULE"))
        listOf("sessionId", "reminderKind", "navigationTarget", "settlementId", "afterpartyId", "settlementKind").forEach { field ->
            check(field in item.path("required").map { it.asText() })
            val property = item.path("properties").path(field)
            check(property.path("nullable").asBoolean() || property.toString().contains("\"null\""))
        }
        check(item.path("properties").path("reminderKind").toString().contains("DAY_BEFORE_REGULAR"))
        check(item.path("properties").path("navigationTarget").toString().contains("SESSION_SCHEDULE"))
        val postIdSchema = item.at("/properties/postId")
        check(postIdSchema.toString().contains("\"integer\""))
        check(postIdSchema.path("nullable").asBoolean() || postIdSchema.toString().contains("\"null\""))
        val page = schemas.path("UserNotificationListResponse")
        check(page.path("required").map { it.asText() }.containsAll(listOf("items", "nextCursor")))
    }
    test("본인 프로필 OpenAPI는 인증·응답 필드·nullable 상태와 오류를 명시한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/users/me").path("get")
        check(operation.path("security").toString().contains("userBearerAuth"))
        check(operation.at("/responses/200/content/application~1json/schema/\$ref").asText() ==
            "#/components/schemas/UserProfileResponse")
        check(operation.at("/responses/401/description").asText() == "AUTHENTICATION_FAILED")
        check(operation.at("/responses/409/description").asText() == "ACTIVE_GENERATION_CONFLICT")
        check(operation.at("/responses/503/description").asText() == "USER_PROFILE_UNAVAILABLE")
        val schema = document.path("components").path("schemas").path("UserProfileResponse")
        val fields = setOf("userId", "name", "membershipStatus", "generationId", "generationNumber", "position", "team")
        check(schema.path("required").map { it.asText() }.toSet() == fields)
        check(schema.path("properties").fieldNames().asSequence().toSet() == fields)
        listOf("membershipStatus", "generationId", "generationNumber", "position", "team").forEach { field ->
            val property = schema.path("properties").path(field)
            check(property.toString().contains("null")) { "$field is not nullable: $property" }
        }
        val teamSchema = document.at("/components/schemas/UserProfileTeamResponse")
        check(teamSchema.path("required").map { it.asText() }.toSet() == setOf("teamId", "teamName"))
        check(schema.at("/properties/team").toString().contains("#/components/schemas/UserProfileTeamResponse"))
        val membershipProperty = schema.at("/properties/membershipStatus")
        val membershipValues = membershipProperty.path("oneOf").flatMap { it.path("enum").map { value -> value.asText() } }.toSet() +
            membershipProperty.path("enum").map { it.asText() }
        check(membershipValues == setOf("PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF")) {
            "프로필 회원 상태 enum이 공개 계약과 다릅니다: $membershipProperty"
        }
        check(document.at("/components/schemas/ErrorResponse/properties/code/enum")
            .map { it.asText() }.contains("USER_PROFILE_UNAVAILABLE"))
    }
    test("가입 심사 목록 OpenAPI에 상태 필터와 상태별 응답이 공개된다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andReturn().response.contentAsString)
        val operation = document.path("paths").path("/api/admin/membership-approvals").path("get")
        check(operation.path("parameters").toString().contains("reviewStatus"))
        check(operation.path("parameters").toString().contains("REJECTED"))
        check(operation.path("security").toString().contains("staffBearerAuth"))
        check(operation.at("/responses/400/description").asText() == "INVALID_MEMBER_REQUEST")
        check(operation.at("/responses/500/description").asText() == "MEMBER_APPROVAL_UNAVAILABLE")
        check(document.path("components").path("schemas").path("ErrorResponse").path("properties").path("code").path("enum")
            .map { it.asText() }.contains("MEMBER_APPROVAL_UNAVAILABLE"))
        check(document.path("components").path("schemas").path("PendingMemberView").path("properties").has("reviewStatus"))
    }
    test("회원 수정 OpenAPI는 선택적 기수·이름 입력과 응답 대상 기수를 명시한다") {
        val raw = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString
        val schemas = objectMapper.readTree(raw).path("components").path("schemas")
        val request = schemas.path("AdminMemberUpdateRequest")
        val required = request.path("required").map { it.asText() }.toSet()
        check(required == setOf("position", "status", "expectedRevision")) { request.toString() }
        val properties = request.path("properties")
        fun enumValues(property: com.fasterxml.jackson.databind.JsonNode): Set<String> {
            val ref = property.path("\$ref").asText()
            val resolved = if (ref.startsWith("#/components/schemas/")) schemas.path(ref.substringAfterLast('/')) else property
            return resolved.path("enum").map { it.asText() }.toSet()
        }
        check(enumValues(properties.path("status")) == setOf("PLAYER", "OB", "COMPLETED_MEMBER", "STAFF", "DEFERRED")) { properties.path("status").toString() }
        val responseStatus = schemas.path("AdminMemberDetailResponse").path("properties").path("status")
        check(enumValues(responseStatus) == setOf("PLAYER", "OB", "COMPLETED_MEMBER", "STAFF", "DEFERRED", "WITHDRAWN")) { responseStatus.toString() }
        val target = properties.path("targetGenerationId")
        check(target.findValues("format").any { it.asText() == "int64" }) { target.toString() }
        check(target.toString().contains("integer"))
        val name = properties.path("name")
        check(name.path("type").asText() == "string") { name.toString() }
        check(name.path("maxLength").asInt() == 100)
        check(!name.has("default")) { "문서 전용 DTO 기본값이 클라이언트 계약에 유출되었습니다: $name" }
        check(schemas.path("AdminMemberDetailResponse").path("required").map { it.asText() }.contains("generationId"))
    }

    test("출결 사유 OpenAPI는 필수 비nullable 문자열과 2~30자 및 400 코드를 제공한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schema = document.path("components").path("schemas").path("SubmitAttendanceReportRequest")
        check(schema.path("required").map { it.asText() }.toSet() == setOf("types", "reason")) { schema.toString() }
        val reason = schema.path("properties").path("reason")
        check(reason.path("type").asText() == "string") { reason.toString() }
        check(!reason.path("nullable").asBoolean())
        check(reason.path("minLength").asInt() == 2 && reason.path("maxLength").asInt() == 30)
        check(document.path("paths").path("/api/attendance-reports").path("post").path("responses").path("400").path("description").asText() == "INVALID_ATTENDANCE_REPORT")
    }


    test("Afterparty OpenAPI는 모든 경로와 초대·응답 enum 및 isMe 필수 Boolean을 제공한다") {
        val document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val paths = document.path("paths")
        val schemas = document.path("components").path("schemas")
        val admin = "/api/admin/afterparties/{afterpartyId}"
        val app = "/api/afterparties/{afterpartyId}"
        listOf(
            "/api/admin/generations/{generationId}/afterparties/recipient-count" to "get",
            "/api/admin/generations/{generationId}/afterparties" to "post",
            "/api/admin/generations/{generationId}/afterparties" to "get",
            admin to "get", admin to "patch", "$admin/team-responses" to "get", "$admin/recipients" to "get",
            "$admin/recipients/{recipientId}/response" to "put",
            "/api/afterparties" to "get", app to "get", "$app/attendees" to "get", "$app/response" to "put",
        ).forEach { (path, method) ->
            check(paths.path(path).has(method)) { "$path $method" }
            val operation = paths.path(path).path(method)
            check(operation.path("security").toString().contains(if (path.startsWith("/api/admin/")) "staffBearerAuth" else "userBearerAuth"))
            listOf("400", "401", "404", "503").forEach { status ->
                check(operation.path("responses").has(status)) { "$path $status" }
                check(operation.path("responses").path(status).path("content").path("application/json").path("schema").path("\$ref").asText() == "#/components/schemas/ErrorResponse") { "$path $status" }
            }
            check(operation.path("responses").has(if (method == "post") "201" else "200"))
        }
        val create = schemas.path("AfterpartyCreateRequest")
        check(create.path("required").map { it.asText() }.toSet() == setOf("title", "content", "startsAt", "deadline", "invitationRoles")) { create.toString() }
        listOf("title", "content").forEach { check(!create.path("properties").path(it).has("maxLength")) }
        val roles = create.path("properties").path("invitationRoles")
        check(roles.path("minItems").asInt() == 1 && roles.path("uniqueItems").asBoolean()) { roles.toString() }
        fun resolved(property: com.fasterxml.jackson.databind.JsonNode): com.fasterxml.jackson.databind.JsonNode =
            if (property.has("\$ref")) schemas.path(property.path("\$ref").asText().substringAfterLast('/')) else property
        val scope = paths.path("/api/afterparties").path("get").path("parameters").single { it.path("name").asText() == "scope" }
        check(scope.path("in").asText() == "query" && !scope.path("required").asBoolean())
        check(scope.path("schema").path("default").asText() == "INVITED") { scope.toString() }
        check(resolved(scope.path("schema")).path("enum").map { it.asText() }.toSet() == setOf("INVITED", "SETTLEMENT"))
        check(resolved(roles.path("items")).path("enum").map { it.asText() }.toSet() == setOf("PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF"))
        val vote = schemas.path("AfterpartyVoteRequest").path("properties").path("response")
        check(resolved(vote).path("enum").map { it.asText() }.toSet() == setOf("ATTENDING", "NOT_ATTENDING"))
        val correction = schemas.path("AdminAfterpartyResponseRequest").path("properties").path("response")
        check(resolved(correction).path("enum").map { it.asText() }.toSet() == setOf("UNANSWERED", "ATTENDING", "NOT_ATTENDING"))
        val listItem = schemas.path("AppAfterpartyListItemResponse")
        check(listItem.path("required").any { it.asText() == "response" })
        val listResponse = listItem.path("properties").path("response").path("oneOf")
        check(listResponse.any { it.path("type").asText() == "null" }) { listItem.toString() }
        val detailResponse = schemas.path("AppAfterpartyDetailResponse").path("properties").path("response")
        val responseValues = resolved(detailResponse).path("enum").map { it.asText() }.toSet()
        check(responseValues == setOf("UNANSWERED", "ATTENDING", "NOT_ATTENDING"))
        check(listResponse.any { resolved(it).path("enum").map { value -> value.asText() }.toSet() == responseValues })
        val attendee = schemas.path("AfterpartyAttendeeResponse")
        check(attendee.path("properties").path("isMe").path("type").asText() == "boolean") { attendee.toString() }
        check(attendee.path("required").map { it.asText() }.contains("isMe"))
        check(!attendee.path("properties").has("me"))
        check(paths.path("$app/attendees").path("get").path("responses").has("403"))
        check(paths.path("$app/response").path("put").path("responses").has("409"))
        check(paths.path(admin).path("patch").path("responses").has("409"))
        val update = schemas.path("AfterpartyUpdateRequest")
        check(update.path("required").map { it.asText() }.toSet() == setOf("title", "content", "startsAt", "deadline")) { update.toString() }
        listOf("title", "content").forEach { check(!update.path("properties").path(it).has("maxLength")) }
        listOf(create, update, schemas.path("AdminAfterpartyResponse"), schemas.path("AppAfterpartyDetailResponse")).forEach { schema ->
            val hyperlink = schema.path("properties").path("hyperlink")
            check(hyperlink.path("type").map { it.asText() }.toSet() == setOf("string", "null")) { hyperlink.toString() }
            check(hyperlink.path("format").asText() == "uri") { hyperlink.toString() }
        }
        listOf("AdminAfterpartyResponse", "AppAfterpartyDetailResponse").forEach { name ->
            check(schemas.path(name).path("required").any { it.asText() == "hyperlink" })
        }
        val errors = schemas.path("ErrorResponse").path("properties").path("code").path("enum").map { it.asText() }
        check(errors.containsAll(listOf("INVALID_AFTERPARTY_REQUEST", "AFTERPARTY_NOT_FOUND", "AFTERPARTY_RESPONSE_REQUIRED", "AFTERPARTY_VOTING_CLOSED", "AFTERPARTY_EDIT_CLOSED", "AFTERPARTY_UNAVAILABLE")))
    }

    test("정산 OpenAPI는10개동작의인증·오류·원문금액·revision및nullable계약을명시한다") {
        val doc=objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val base="/api/afterparties/{afterpartyId}"
        val root="$base/settlements"
        val detail="$root/{settlementId}"
        val schemas=doc.path("components").path("schemas")
        listOf("$base/settlement-participants" to "get", "$base/settlement-images/presign" to "post",root to "post",root to "get",detail to "get",detail to "put",
            "$detail/edit" to "get","$detail/payment" to "put","$detail/summary" to "get","$detail/recipients" to "get").forEach{(path,method)->
            val op=doc.path("paths").path(path).path(method)
            check(op.path("security").toString().contains("userBearerAuth"))
            listOf("400","401","403","404","409","503").forEach{code->
                check(op.path("responses").path(code).at("/content/application~1json/schema/\$ref").asText()=="#/components/schemas/ErrorResponse"){"$path $code"}
            }
        }
        fun responseSchema(path: String) = doc.path("paths").path(path).path("get")
            .at("/responses/200/content/application~1json/schema/\$ref").asText()
        listOf("$base/settlement-participants" to "get", "$base/settlement-images/presign" to "post", root to "post")
            .forEach { (path, method) ->
                val description = doc.path("paths").path(path).path(method).path("description").asText()
                check("참석 응답과 관계없이 투표 마감 시각부터" in description) { "$method $path" }
                val conflict = doc.path("paths").path(path).path(method).at("/responses/409/description")
                check(conflict.asText().contains("SETTLEMENT_VOTING_OPEN")) { "$method $path" }
            }
        check(responseSchema("$base/settlement-participants") == "#/components/schemas/SettlementCandidatesResponse")
        check(responseSchema("$detail/recipients") == "#/components/schemas/SettlementPeopleResponse")
        check(schemas.path("SettlementCandidatesResponse").at("/properties/items/items/\$ref").asText()
            == "#/components/schemas/SettlementCandidateResponse")
        val candidate = schemas.path("SettlementCandidateResponse")
        check("generationIds" in candidate.path("required").map { it.asText() })
        check(candidate.at("/properties/generationIds/type").asText() == "array")
        check(candidate.at("/properties/generationIds/items/type").asText() == "integer")
        check(candidate.at("/properties/generationIds/items/format").asText() == "int64")
        check(!schemas.path("SettlementPersonResponse").path("properties").has("generationIds"))
        val create=schemas.path("SettlementWriteRequest")
        check(create.path("required").map{it.asText()}.containsAll(listOf("bank","accountNumber","accountHolder","totalAmount","perPersonAmount","imageIds")))
        listOf("SettlementWriteRequest", "SettlementUpdateRequest", "SettlementDetailResponse").forEach { name ->
            val dto = schemas.path(name)
            check(dto.at("/properties/recipientUserIds/items/format").asText() == "int64")
            check(dto.path("properties").has("recipientIds"))
        }
        check(create.path("required").none { it.asText() in setOf("recipientIds", "recipientUserIds") })
        check(!create.path("properties").has("expectedRevision"))
        check(schemas.path("SettlementUpdateRequest").path("required").map{it.asText()}.contains("expectedRevision"))
        check(create.at("/properties/accountNumber/type").asText()=="string")
        check(create.at("/properties/totalAmount/format").asText()=="int64")
        check(create.at("/properties/imageIds/maxItems").asInt()==5)
        listOf("SettlementListItemResponse","SettlementDetailResponse","SettlementPersonResponse").forEach{name->
            val dto=schemas.path(name)
            check(dto.at("/properties/isMe/type").asText()=="boolean")
            check("isMe" in dto.path("required").map{it.asText()})
            check(!dto.path("properties").has("me"))
        }
        mapOf("SettlementPhotoResponse" to listOf("readUrl","expiresAt","retentionExpiresAt"),
            "SettlementDetailResponse" to listOf("statusChangedAt"),
            "SettlementPersonResponse" to listOf("recipientId","teamId","teamName","position","paymentStatus","statusChangedAt")).forEach{(name,fields)->
            val dto=schemas.path(name)
            fields.forEach{field->check(field in dto.path("required").map{it.asText()})
                val p=dto.path("properties").path(field);check(p.path("nullable").asBoolean() || p.toString().contains("\"null\"")) { "$name $field" }}
        }
        val errors=schemas.at("/ErrorResponse/properties/code/enum").map{it.asText()}
        check(errors.containsAll(listOf("INVALID_SETTLEMENT_REQUEST","SETTLEMENT_FORBIDDEN","SETTLEMENT_NOT_FOUND","SETTLEMENT_REVISION_CONFLICT","SETTLEMENT_FINANCIAL_EDIT_LOCKED","SETTLEMENT_VOTING_OPEN","SETTLEMENT_UNAVAILABLE")))
    }

    test("정산 목록 OpenAPI는 기본값이 false인 선택 전체 조회 옵션과 기존 응답을 명시한다") {
        val doc = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk).andReturn().response.contentAsString)
        val operation = doc.at("/paths/~1api~1afterparties~1{afterpartyId}~1settlements/get")
        val all = operation.path("parameters").single { it.path("name").asText() == "all" }
        check(all.path("in").asText() == "query")
        check(!all.path("required").asBoolean())
        check(all.at("/schema/type").asText() == "boolean")
        check(all.at("/schema/default").isBoolean && !all.at("/schema/default").asBoolean())
        check(operation.path("parameters").any { it.path("name").asText() == "cursor" && !it.path("required").asBoolean() })
        check(operation.at("/responses/200/content/application~1json/schema/\$ref").asText() == "#/components/schemas/SettlementListResponse")
    }

    test("운영진 알림 요청과 이력의 직군은 필수 non-null 9개 enum을 제공한다") {
        val doc=objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas=doc.path("components").path("schemas")
        fun resolve(node:com.fasterxml.jackson.databind.JsonNode):com.fasterxml.jackson.databind.JsonNode {
            val ref=node.path("\$ref").asText()
            return if(ref.startsWith("#/components/schemas/"))schemas.path(ref.substringAfterLast('/'))else node
        }
        val values=setOf("ALL","PM","DESIGN","ANDROID","IOS","MOBILE","WEB","SERVER","AI_NATIVE")
        listOf("CreateNotificationRequest","NotificationHistoryItemResponse").forEach{name->
            val dto=schemas.path(name)
            check("position" in dto.path("required").map{it.asText()}) { "$name.position must be required" }
            val property=dto.path("properties").path("position")
            val position=resolve(property)
            check(position.path("enum").map{it.asText()}.toSet()==values) { "$name $position" }
            check(position.path("type").asText()=="string") { "$name $position" }
            check(!property.path("nullable").asBoolean() && !position.path("nullable").asBoolean())
            check(!property.toString().contains("\"null\"") && !position.toString().contains("\"null\""))
        }
        fun enumValues(node:com.fasterxml.jackson.databind.JsonNode):Set<String> {
            val resolved=resolve(node)
            return resolved.path("enum").filter{it.isTextual}.map{it.asText()}.toSet()+
                listOf("oneOf","anyOf","allOf").flatMap{kind->resolved.path(kind).flatMap{enumValues(it)}}
        }
        val memberPosition=schemas.path("AdminMemberUpdateRequest").path("properties").path("position")
        check(enumValues(memberPosition)==values-"ALL") { memberPosition.toString() }
        val path=doc.path("paths").path("/api/admin/notifications")
        val post=path.path("post");val get=path.path("get")
        check(post.path("responses").has("202") && get.path("responses").has("200"))
        check(post.path("parameters").any{it.path("name").asText()=="Idempotency-Key" && it.path("required").asBoolean()})
        val scheduled=schemas.path("CreateNotificationRequest").path("properties").path("scheduledAt")
        check("scheduledAt" !in schemas.path("CreateNotificationRequest").path("required").map{it.asText()})
        check(scheduled.path("nullable").asBoolean() || scheduled.toString().contains("\"null\""))
        check(get.path("parameters").any{it.path("name").asText()=="cursor" && !it.path("required").asBoolean()})
    }

    test("어드민 세션 목록은 마감 상태와 nullable 마감 시각을 필수 필드로 제공한다") {
        val doc=objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas=doc.path("components").path("schemas")
        val item=schemas.path("AdminSessionResponse")
        check(item.path("required").map{it.asText()}.containsAll(listOf("attendancePhase","attendanceClosedAt")))
        fun resolve(node:com.fasterxml.jackson.databind.JsonNode):com.fasterxml.jackson.databind.JsonNode {
            val ref=node.path("\$ref").asText()
            return if(ref.startsWith("#/components/schemas/"))schemas.path(ref.substringAfterLast('/'))else node
        }
        val phase=resolve(item.path("properties").path("attendancePhase"))
        check(phase.path("type").asText()=="string")
        check(phase.path("enum").map{it.asText()}.toSet()==setOf("OPEN","CLOSED"))
        check(!phase.path("nullable").asBoolean() && !phase.toString().contains("\"null\""))
        val closedAt=item.path("properties").path("attendanceClosedAt")
        check(closedAt.findValues("format").any{it.asText()=="date-time"})
        check(closedAt.path("nullable").asBoolean() || closedAt.toString().contains("\"null\""))
        val summary=resolve(schemas.path("AttendanceSummaryResponse").path("properties").path("status"))
        check(summary.path("enum").map{it.asText()}.toSet()==setOf("NOT_STARTED","STARTED"))
        check(schemas.path("SessionListResponse").at("/properties/sessions/items/\$ref").asText()=="#/components/schemas/AdminSessionResponse")
    }

    test("공통 승인 제한과 로그인 심사 상태가 실제 OpenAPI에 표현된다") {
        val doc = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val schemas = doc.path("components").path("schemas")
        val user = schemas.path("UserResponse")
        check("reviewStatus" in user.path("required").map { it.asText() })
        val state = user.path("properties").path("reviewStatus")
        check(state.toString().contains("null"))
        val allEnum = state.findValues("enum").flatMap { it.map { value -> value.asText() } }
        check(allEnum.containsAll(listOf("PENDING", "APPROVED", "REJECTED")))
        check(!schemas.path("UserProfileResponse").path("properties").has("reviewStatus"))
        val codes = schemas.path("ErrorResponse").path("properties").path("code").path("enum").map { it.asText() }
        check(codes.containsAll(listOf("MEMBER_APPROVAL_REQUIRED", "MEMBER_APPROVAL_CHECK_UNAVAILABLE")))
        doc.path("paths").fields().forEach { (path, pathItem) ->
            pathItem.fields().forEach { (method, operation) ->
                if (backend.yappplus.auth.UserApiAccessPolicy.requiresApproval(method.uppercase(), path)) {
                    check(operation.path("responses").path("403").path("description").asText().contains("MEMBER_APPROVAL_REQUIRED")) { "$method $path" }
                    check(operation.path("responses").path("503").path("description").asText().contains("MEMBER_APPROVAL_CHECK_UNAVAILABLE")) { "$method $path" }
                }
            }
        }
        val apple = doc.path("paths").path("/api/auth/oidc/apple/native-authentications").path("post").path("responses").path("503")
        check(apple.path("description").asText().contains("APPLE_REVOKE_PENDING"))
        check(apple.path("description").asText().contains("MEMBER_APPROVAL_CHECK_UNAVAILABLE"))
        check(apple.path("headers").has("Retry-After"))
        val profile = doc.path("paths").path("/api/users/me").path("get").path("responses")
        check(!profile.path("403").toString().contains("MEMBER_APPROVAL_REQUIRED"))
    }

    test("STAFF 정정의 복수 선택 및 마감 이후 거절을 OpenAPI에 명시한다") {
        val doc = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
        val request = doc.path("components").path("schemas").path("OverrideAttendanceRequest")
        check(request.path("properties").path("statuses").has("items"))
        check("statuses" in request.path("required").map { it.asText() })
        check(!request.path("properties").has("checkedInAt"))
        check(!request.path("properties").has("earlyLeaveAt"))
        val path = doc.path("paths").path("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}").path("patch")
        check(path.path("description").asText().contains("전체 교체"))
        check(path.path("responses").path("409").path("description").asText().contains("ATTENDANCE_CORRECTION_CLOSED"))
        check(path.path("responses").has("200"))
        check(path.path("responses").path("400").path("description").asText().contains("INVALID_ATTENDANCE_REQUEST"))
        check(path.path("responses").path("503").path("description").asText().contains("ATTENDANCE_UNAVAILABLE"))
        check(doc.path("paths").path("/api/sessions/current-week").path("get").path("description").asText().contains("결석·공결"))
    }

})
