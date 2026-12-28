package backend.yappplus.docs

import backend.yappplus.auth.UserApiAccessPolicy
import backend.yappplus.auth.ApiErrorCode
import io.swagger.v3.oas.annotations.media.Schema as SchemaAnnotation
import io.swagger.v3.oas.models.Operation
import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.ComposedSchema
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.MediaType
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import kotlin.reflect.full.primaryConstructor

/** Fixes contracts which springdoc cannot infer from Kotlin defaults and controller-local exception handlers. */
@Configuration(proxyBeanMethods = false)
class ApiContractCustomizer {
    @Bean
    fun apiContract(): OpenApiCustomizer = OpenApiCustomizer { document ->
        document.components.schemas.forEach { (name, schema) ->
            val model = schemaClass(name)
            val parameters = model?.kotlin?.primaryConstructor?.parameters.orEmpty()
            val isRequest = name.endsWith("Request")
            parameters.forEach { parameter ->
                val kotlinName = parameter.name ?: return@forEach
                val fieldName = model?.declaredFields?.firstOrNull { it.name == kotlinName }
                    ?.getAnnotation(SchemaAnnotation::class.java)?.name?.takeIf(String::isNotBlank) ?: kotlinName
                if (fieldName in schema.properties.orEmpty() && (!isRequest || !parameter.isOptional) &&
                    !(name == "ErrorResponse" && fieldName == "fieldErrors")) {
                    schema.addRequiredItem(fieldName)
                }
            }
            schema.properties?.toMap()?.forEach { (fieldName, property) ->
                if (name in setOf("RegisterGenerationRosterRequest", "GenerationRosterEntryRequest")) {
                    property.types = property.types?.filterNot { it == "null" }?.toMutableSet()
                } else if (property.types?.contains("null") == true && !property.`enum`.isNullOrEmpty() && property.`enum`?.contains(null) != true) {
                    property.types = property.types.filterNot { it == "null" }.toMutableSet()
                    val nullSchema = Schema<Any>().apply { types = mutableSetOf("null") }
                    schema.properties[fieldName] = ComposedSchema().apply { oneOf = listOf(property, nullSchema) }
                }
            }
        }
        document.components.schemas["ErrorResponse"]?.properties?.get("code")?.let { code ->
            code.`enum` = ApiErrorCode.entries.map { it.name }
        }

        document.paths.forEach { (path, item) ->
            item.readOperationsMap().forEach { (method, operation) ->
                val key = "${method.name} $path"
                val errors = operationErrors[key].orEmpty().toMutableMap()
                if (path.startsWith("/api/admin/") && key != "POST /api/admin/auth/sessions") {
                    errors["401"] = "STAFF_AUTHENTICATION_FAILED"
                } else if (operation.security?.any { it.containsKey("userBearerAuth") } == true) {
                    errors["401"] = "AUTHENTICATION_FAILED"
                }
                if (UserApiAccessPolicy.permitsPendingDevice(method.name, path)) {
                    operation.description = listOfNotNull(operation.description, "APPROVED/PENDING만 현재 세션의 기기 관리를 허용한다. REJECTED/Member 없음은 MEMBER_APPROVAL_REQUIRED이며 다른 앱 업무의 승인 조건은 유지한다.").joinToString(" ")
                }
                if (UserApiAccessPolicy.requiresApproval(method.name, path)) {
                    listOf("403" to "MEMBER_APPROVAL_REQUIRED", "503" to "MEMBER_APPROVAL_CHECK_UNAVAILABLE").forEach { (status, code) ->
                        errors[status] = listOfNotNull(errors[status], operation.responses[status]?.description, code).distinct().joinToString("; ")
                    }
                }
                if (key in setOf("POST /api/auth/oidc/kakao/native-authentications", "POST /api/auth/oidc/google/native-authentications", "POST /api/auth/oidc/apple/native-authentications", "POST /api/auth/oidc/mobile-handoffs", "GET /api/auth/oidc/kakao/callback", "GET /api/auth/oidc/google/callback", "POST /api/auth/oidc/apple/callback")) {
                    errors["503"] = listOfNotNull(errors["503"], operation.responses["503"]?.description, "MEMBER_APPROVAL_CHECK_UNAVAILABLE").distinct().joinToString("; ")
                }
                operation.responses.filterKeys { it.firstOrNull() in listOf('4', '5') }.forEach { (status, response) ->
                    if ((status != "403" || errors.containsKey(status)) &&
                        !(key == "POST /api/admin/generations/{generationId}/roster-registrations" && status == "422")) {
                        setErrorContent(response)
                    }
                }
                errors.forEach { (status, code) ->
                    val response = operation.responses[status] ?: ApiResponse().description(code).also {
                        operation.responses.addApiResponse(status, it)
                    }
                    response.description = code
                    setErrorContent(response)
                }
                if (path.startsWith("/api/")) {
                    listOf("401", "403", "503").mapNotNull(operation.responses::get).forEach { response ->
                        response.addHeaderObject(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, Header()
                            .description("허용된 교차 출처 요청의 Origin").schema(StringSchema()))
                        response.addHeaderObject(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, Header()
                            .description("허용된 교차 출처 요청에서 자격 증명 사용 허용")
                            .schema(StringSchema().apply { setEnum(listOf("true")) }))
                    }
                }
                operation.responses.filterKeys { it.firstOrNull() == '2' }.values.forEach(::setJsonContent)
            }
        }
    }

    private fun setErrorContent(response: ApiResponse) {
        response.content = Content().addMediaType(
            "application/json",
            MediaType().schema(Schema<Any>().apply { `$ref` = "#/components/schemas/ErrorResponse" }),
        )
    }

    private fun setJsonContent(response: ApiResponse) {
        val body = response.content?.get("*/*") ?: return
        response.content.remove("*/*")
        response.content.addMediaType("application/json", body)
    }

    private fun schemaClass(name: String): Class<*>? = schemaPackages.firstNotNullOfOrNull { packageName ->
        runCatching { Class.forName("$packageName.$name") }.getOrNull()
    }

    private companion object {
        val schemaPackages = listOf(
            "backend.yappplus.auth",
            "backend.yappplus.staff",
            "backend.yappplus.session",
            "backend.yappplus.team",
            "backend.yappplus.member",
            "backend.yappplus.user",
            "backend.yappplus.post",
            "backend.yappplus.notification",
            "backend.yappplus.attendance",
            "backend.yappplus.gathering",
            "backend.yappplus.member.application",
            "backend.yappplus.attendance.application",
            "backend.yappplus.user.application",
        )

        val operationErrors = mapOf(
            "GET /api/admin/generations/{generationId}" to mapOf(
                "400" to "INVALID_REQUEST", "404" to "GENERATION_NOT_FOUND", "500" to "GENERATION_QUERY_FAILED",
            ),
            "GET /api/admin/generations" to mapOf("500" to "GENERATION_QUERY_FAILED"),
            "GET /api/admin/notifications" to mapOf("400" to "INVALID_NOTIFICATION_HISTORY_CURSOR", "503" to "NOTIFICATION_UNAVAILABLE"),
            "GET /api/users/me/notifications" to mapOf("400" to "INVALID_USER_NOTIFICATION_CURSOR", "503" to "NOTIFICATION_UNAVAILABLE"),
            "POST /api/admin/notifications" to mapOf("400" to "INVALID_NOTIFICATION_REQUEST", "409" to "NOTIFICATION_CONFLICT", "503" to "NOTIFICATION_UNAVAILABLE"),
            "POST /api/admin/notifications/{notificationId}/cancel" to mapOf("404" to "NOTIFICATION_NOT_FOUND", "409" to "NOTIFICATION_CONFLICT"),
            "PUT /api/users/me/notification-devices/{installationId}" to mapOf("400" to "INVALID_NOTIFICATION_DEVICE_REQUEST", "409" to "NOTIFICATION_DEVICE_CONFLICT"),
            "DELETE /api/users/me/notification-devices/{installationId}" to mapOf("400" to "INVALID_NOTIFICATION_DEVICE_REQUEST"),
            "POST /api/admin/generations/{generationId}/roster-registrations" to mapOf(
                "400" to "INVALID_REQUEST", "404" to "GENERATION_NOT_FOUND", "409" to "ROSTER_CONFLICT",
                "500" to "ROSTER_PERSISTENCE_FAILED",
            ),
            "GET /api/admin/generations/{generationId}/roster-entries" to mapOf(
                "400" to "INVALID_ROSTER_LIST_REQUEST", "404" to "GENERATION_NOT_FOUND", "500" to "ROSTER_QUERY_FAILED",
            ),
            "GET /api/attendance-history" to mapOf("400" to "INVALID_ATTENDANCE_HISTORY_CURSOR", "409" to "ACTIVE_GENERATION_CONFLICT"),
            "GET /api/attendance-scores/me" to mapOf("403" to "ATTENDANCE_SCORE_NOT_ELIGIBLE", "404" to "CURRENT_GENERATION_NOT_FOUND", "409" to "ACTIVE_GENERATION_CONFLICT", "500" to "ATTENDANCE_SCORE_INCONSISTENT"),
            "GET /api/admin/generations/{generationId}/attendance-statistics" to mapOf(
                "400" to "INVALID_REQUEST", "404" to "GENERATION_NOT_FOUND", "500" to "ATTENDANCE_SCORE_INCONSISTENT", "503" to "ATTENDANCE_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/memberships/{membershipId}/attendance-statistics" to mapOf(
                "404" to "GENERATION_NOT_FOUND|MEMBERSHIP_NOT_FOUND", "500" to "ATTENDANCE_SCORE_INCONSISTENT", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/admin/auth/sessions" to mapOf("400" to "INVALID_STAFF_AUTHENTICATION_REQUEST", "401" to "STAFF_AUTHENTICATION_FAILED"),
            "GET /api/admin/generations/{generationId}/sessions" to mapOf("400" to "INVALID_SESSION_REQUEST", "404" to "GENERATION_NOT_FOUND"),
            "POST /api/admin/generations/{generationId}/sessions" to mapOf("400" to "INVALID_SESSION_REQUEST", "404" to "GENERATION_NOT_FOUND", "409" to "SESSION_DATE_CONFLICT"),
            "PUT /api/admin/generations/{generationId}/sessions/{sessionId}" to mapOf("400" to "INVALID_SESSION_REQUEST", "404" to "SESSION_NOT_FOUND", "409" to "SESSION_UPDATE_CONFLICT|SESSION_DATE_CONFLICT"),
            "DELETE /api/admin/generations/{generationId}/sessions/{sessionId}" to mapOf("404" to "SESSION_NOT_FOUND", "409" to "SESSION_DELETE_CONFLICT"),
            "GET /api/admin/membership-approvals" to mapOf("400" to "INVALID_MEMBER_REQUEST", "500" to "MEMBER_APPROVAL_UNAVAILABLE"),
            "GET /api/admin/membership-approvals/{memberId}" to mapOf("404" to "MEMBER_NOT_FOUND"),
            "GET /api/admin/users/{userId}/retained-history" to mapOf("400" to "INVALID_HISTORY_REQUEST", "404" to "USER_NOT_FOUND", "503" to "RETAINED_HISTORY_UNAVAILABLE"),
            "DELETE /api/users/me" to mapOf("503" to "USER_WITHDRAWAL_FAILED"),
            "GET /api/users/me" to mapOf("409" to "ACTIVE_GENERATION_CONFLICT", "503" to "USER_PROFILE_UNAVAILABLE"),
            "GET /api/admin/membership-approvals/{memberId}/roster-candidates" to mapOf("400" to "INVALID_MEMBER_REQUEST", "404" to "MEMBER_NOT_FOUND"),
            "GET /api/admin/generations/{generationId}/members" to mapOf("400" to "INVALID_MEMBER_REQUEST|INVALID_MEMBER_CURSOR", "404" to "GENERATION_NOT_FOUND", "500" to "ATTENDANCE_SCORE_INCONSISTENT", "503" to "MEMBER_DATA_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/members/{memberId}" to mapOf("404" to "GENERATION_NOT_FOUND|MEMBER_NOT_FOUND", "500" to "ATTENDANCE_SCORE_INCONSISTENT", "503" to "MEMBER_DATA_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/member-team-options" to mapOf("404" to "GENERATION_NOT_FOUND", "503" to "MEMBER_DATA_UNAVAILABLE"),
            "PUT /api/admin/generations/{generationId}/members/{memberId}" to mapOf("400" to "INVALID_MEMBER_REQUEST", "404" to "GENERATION_NOT_FOUND|MEMBER_NOT_FOUND", "409" to "MEMBER_UPDATE_CONFLICT|MEMBER_UPDATE_INELIGIBLE", "500" to "ATTENDANCE_SCORE_INCONSISTENT", "503" to "MEMBER_DATA_UNAVAILABLE"),
            "POST /api/admin/membership-approvals/{memberId}/approve" to mapOf("400" to "INVALID_MEMBER_REQUEST", "404" to "MEMBER_NOT_FOUND", "409" to "MEMBER_CONFLICT"),
            "POST /api/admin/membership-approvals/{memberId}/reject" to mapOf("400" to "INVALID_MEMBER_REQUEST", "404" to "MEMBER_NOT_FOUND", "409" to "MEMBER_CONFLICT"),
            "POST /api/admin/generations/{generationId}/teams" to mapOf("400" to "INVALID_TEAM_REQUEST", "404" to "GENERATION_NOT_FOUND|TEAM_MEMBER_NOT_FOUND", "409" to "TEAM_NAME_CONFLICT|TEAM_MEMBER_INELIGIBLE|TEAM_ASSIGNMENT_STALE"),
            "GET /api/admin/generations/{generationId}/teams" to mapOf("404" to "GENERATION_NOT_FOUND"),
            "GET /api/admin/generations/{generationId}/teams/{teamId}" to mapOf("404" to "GENERATION_NOT_FOUND|TEAM_NOT_FOUND"),
            "PUT /api/admin/generations/{generationId}/teams/{teamId}" to mapOf("400" to "INVALID_TEAM_REQUEST", "404" to "GENERATION_NOT_FOUND|TEAM_NOT_FOUND", "409" to "TEAM_NAME_CONFLICT|TEAM_VERSION_CONFLICT"),
            "DELETE /api/admin/generations/{generationId}/teams/{teamId}" to mapOf("404" to "GENERATION_NOT_FOUND|TEAM_NOT_FOUND"),
            "GET /api/admin/generations/{generationId}/team-member-candidates" to mapOf("404" to "GENERATION_NOT_FOUND"),
            "PUT /api/admin/generations/{generationId}/teams/{teamId}/members" to mapOf("400" to "INVALID_TEAM_REQUEST", "404" to "GENERATION_NOT_FOUND|TEAM_NOT_FOUND|TEAM_MEMBER_NOT_FOUND", "409" to "TEAM_MEMBER_INELIGIBLE|TEAM_VERSION_CONFLICT|TEAM_ASSIGNMENT_STALE"),
            "POST /api/admin/generations/{generationId}/post-images/presign" to mapOf("400" to "INVALID_POST_REQUEST|INVALID_POST_IMAGE", "404" to "GENERATION_NOT_FOUND", "503" to "POST_IMAGE_STORAGE_FAILED"),
            "POST /api/admin/generations/{generationId}/posts" to mapOf("400" to "INVALID_POST_REQUEST|EMPTY_POST_AUDIENCE|INVALID_POST_IMAGE", "404" to "GENERATION_NOT_FOUND", "409" to "POST_IDEMPOTENCY_CONFLICT|POST_IMAGE_CONFLICT", "503" to "POST_IMAGE_STORAGE_FAILED"),
            "GET /api/admin/generations/{generationId}/posts" to mapOf("400" to "INVALID_POST_REQUEST|INVALID_POST_CURSOR", "404" to "GENERATION_NOT_FOUND", "500" to "POST_QUERY_FAILED", "503" to "POST_QUERY_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/posts/{postId}" to mapOf("404" to "GENERATION_NOT_FOUND|POST_NOT_FOUND", "500" to "POST_QUERY_FAILED", "503" to "POST_QUERY_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/posts/{postId}/recipients" to mapOf("400" to "INVALID_POST_CURSOR", "404" to "GENERATION_NOT_FOUND|POST_NOT_FOUND"),
            "GET /api/posts" to mapOf("400" to "INVALID_POST_REQUEST|INVALID_POST_CURSOR"),
            "GET /api/posts/{postId}" to mapOf("400" to "INVALID_POST_REQUEST", "404" to "POST_NOT_FOUND", "503" to "POST_IMAGE_STORAGE_FAILED"),
            "PUT /api/posts/{postId}/read" to mapOf("400" to "INVALID_POST_REQUEST", "404" to "POST_NOT_FOUND"),
            "PATCH /api/admin/generations/{generationId}/posts/{postId}" to mapOf("400" to "INVALID_POST_REQUEST|INVALID_POST_IMAGE", "404" to "GENERATION_NOT_FOUND|POST_NOT_FOUND", "409" to "POST_IMAGE_CONFLICT", "500" to "POST_QUERY_FAILED", "503" to "POST_QUERY_UNAVAILABLE|POST_IMAGE_STORAGE_FAILED"),
            "DELETE /api/admin/generations/{generationId}/posts/{postId}" to mapOf("400" to "INVALID_POST_REQUEST", "404" to "GENERATION_NOT_FOUND|POST_NOT_FOUND"),
            "GET /api/admin/generations/{generationId}/sessions/{sessionId}/attendance" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND"),
            "GET /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}" to mapOf(
                "400" to "INVALID_ATTENDANCE_DETAIL_CURSOR|INVALID_ATTENDANCE_REQUEST", "404" to "ATTENDANCE_DETAIL_NOT_FOUND", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "TEAM_ATTENDANCE_CLOSE_TOO_EARLY|TEAM_ATTENDANCE_PENDING", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close/cancel" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND"),
            "PATCH /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}" to mapOf("400" to "INVALID_ATTENDANCE_REQUEST", "404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "ATTENDANCE_CORRECTION_CLOSED", "503" to "ATTENDANCE_UNAVAILABLE"),
            "PATCH /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND", "503" to "ATTENDANCE_UNAVAILABLE"),
            "GET /api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND|ATTENDANCE_CODE_NOT_ISSUED"),
            "POST /api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "ATTENDANCE_CODE_CONFLICT|ATTENDANCE_CODE_UPDATE_FAILED"),
            "POST /api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code/reissue" to mapOf("404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "ATTENDANCE_CODE_CONFLICT|ATTENDANCE_CODE_UPDATE_FAILED"),
            "PUT /api/attendance-reports/{reportId}" to mapOf("400" to "INVALID_ATTENDANCE_REPORT", "403" to "ATTENDANCE_REPORT_NOT_ELIGIBLE", "404" to "ATTENDANCE_REPORT_NOT_FOUND", "409" to "ATTENDANCE_REPORT_UNAVAILABLE", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/attendance-reports" to mapOf("400" to "INVALID_ATTENDANCE_REPORT", "403" to "ATTENDANCE_REPORT_NOT_ELIGIBLE", "404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "ATTENDANCE_REPORT_UNAVAILABLE|ATTENDANCE_REPORT_SESSION_CONFLICT|ATTENDANCE_REPORT_SESSION_CHANGED|ATTENDANCE_REPORT_ALREADY_EXISTS", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/attendance-verifications" to mapOf("400" to "INVALID_ATTENDANCE_CODE", "404" to "ATTENDANCE_SESSION_NOT_FOUND", "409" to "ATTENDANCE_UNAVAILABLE", "503" to "ATTENDANCE_UNAVAILABLE"),
            "POST /api/sessions/{sessionId}/team-attendance-photos/presign" to mapOf("400" to "TEAM_PHOTO_INVALID", "403" to "TEAM_PHOTO_NOT_ELIGIBLE", "404" to "TEAM_PHOTO_NOT_FOUND", "409" to "TEAM_PHOTO_UNAVAILABLE", "503" to "TEAM_PHOTO_STORAGE_FAILED"),
            "POST /api/sessions/{sessionId}/team-attendance-photos" to mapOf("400" to "TEAM_PHOTO_INVALID", "403" to "TEAM_PHOTO_NOT_ELIGIBLE", "404" to "TEAM_PHOTO_NOT_FOUND", "409" to "TEAM_PHOTO_UNAVAILABLE", "503" to "TEAM_PHOTO_STORAGE_FAILED"),
            "GET /api/sessions/{sessionId}/team-members" to mapOf("403" to "TEAM_PHOTO_NOT_ELIGIBLE", "404" to "TEAM_PHOTO_NOT_FOUND", "409" to "TEAM_PHOTO_UNAVAILABLE", "503" to "TEAM_PHOTO_STORAGE_FAILED"),
            "GET /api/sessions/current-week/team-attendance-photos" to mapOf(
                "403" to "TEAM_PHOTO_PROGRESS_NOT_ELIGIBLE", "404" to "TEAM_PHOTO_NOT_FOUND",
                "409" to "ACTIVE_GENERATION_CONFLICT", "503" to "ATTENDANCE_UNAVAILABLE",
            ),
            "GET /api/sessions/{sessionId}/team-attendance-photos" to mapOf("403" to "TEAM_PHOTO_NOT_ELIGIBLE", "404" to "TEAM_PHOTO_NOT_FOUND", "409" to "TEAM_PHOTO_UNAVAILABLE", "503" to "TEAM_PHOTO_STORAGE_FAILED"),
            "GET /api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos" to mapOf("404" to "TEAM_PHOTO_NOT_FOUND", "503" to "ATTENDANCE_UNAVAILABLE, TEAM_PHOTO_STORAGE_FAILED"),
            "POST /api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos/{photoId}/decision" to mapOf("400" to "TEAM_PHOTO_INVALID", "404" to "TEAM_PHOTO_NOT_FOUND", "409" to "TEAM_PHOTO_UNAVAILABLE", "503" to "ATTENDANCE_UNAVAILABLE"),
        )
    }
}
