package backend.yappplus.auth

import backend.yappplus.auth.application.AppleNotificationInvalidException
import backend.yappplus.auth.application.AppleNotificationPort
import backend.yappplus.auth.application.AppleNotificationUnavailableException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.parameters.RequestBody as OpenApiRequestBody
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class AppleNotificationRequest(
    @field:Schema(description = "Apple 계정 변경 알림 JWS")
    val payload: String,
)

@RestController
@RequestMapping("/api/auth/oidc/apple")
@ConditionalOnProperty(prefix = "yappplus.oidc.apple", name = ["notification-enabled"], havingValue = "true")
@Tag(name = "Authentication")
class AppleNotificationController(private val notifications: AppleNotificationPort) {
    @Operation(summary = "Apple 계정 변경 알림", description = "Apple JWS의 서명, 발급자, 대상과 발급 시각을 검증하고 계정 상태 및 YAPP 세션을 반영한다.")
    @OpenApiRequestBody(required = true, content = [Content(schema = Schema(implementation = AppleNotificationRequest::class))])
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "새 알림 또는 중복·지난 알림 처리 완료"),
            ApiResponse(responseCode = "400", description = "JWS 또는 payload 검증 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "503", description = "Apple 공개키 일시 조회 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "500", description = "알림 저장 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @PostMapping("/notifications")
    fun receive(@RequestBody request: AppleNotificationRequest): ResponseEntity<Void> {
        notifications.process(request.payload)
        return ResponseEntity.ok().build()
    }

    @ExceptionHandler(AppleNotificationInvalidException::class)
    fun invalid(): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ErrorResponse(ApiErrorCode.APPLE_NOTIFICATION_INVALID.name, "Apple 계정 알림이 유효하지 않습니다."))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun malformed(): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ErrorResponse(ApiErrorCode.APPLE_NOTIFICATION_INVALID.name, "Apple 계정 알림이 유효하지 않습니다."))

    @ExceptionHandler(AppleNotificationUnavailableException::class)
    fun unavailable(): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse(ApiErrorCode.APPLE_NOTIFICATION_UNAVAILABLE.name, "Apple 공개키를 확인할 수 없습니다."))

    @ExceptionHandler(Exception::class)
    fun failed(): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse(ApiErrorCode.APPLE_NOTIFICATION_FAILED.name, "Apple 계정 알림을 저장할 수 없습니다."))
}
