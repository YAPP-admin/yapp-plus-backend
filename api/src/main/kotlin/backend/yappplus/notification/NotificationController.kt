package backend.yappplus.notification

import backend.yappplus.auth.AUTHENTICATED_SESSION_ID_ATTRIBUTE
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.notification.application.*
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

data class CreateNotificationRequest(val content: String, val targetRole: NotificationTargetRole,
                                     @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val position: AdminNotificationPosition, val scheduledAt: OffsetDateTime? = null)
data class CreatedNotificationResponse(val id: Long, val status: NotificationStatus, val scheduledAt: Instant?)
data class RegisterNotificationDeviceRequest(val platform: DevicePlatform, val registrationToken: String)
data class NotificationHistoryItemResponse(
    val id: Long,
    val content: String,
    val targetRole: NotificationTargetRole,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val position: AdminNotificationPosition,
    val status: NotificationHistoryStatus,
    val referenceAt: Instant,
)
data class NotificationHistoryPageResponse(val items: List<NotificationHistoryItemResponse>, val nextCursor: String?)

@RestController
@RequestMapping("/api/admin/notifications")
@Tag(name = "Admin Notifications", description = "Staff 알림 발송·예약·취소")
@SecurityRequirement(name = "staffBearerAuth")
class AdminNotificationController(
    private val service: NotificationService,
    private val historyService: NotificationHistoryService,
    @Value("\${yappplus.notification.send-enabled:false}") private val sendEnabled: Boolean,
) {
    @GetMapping
    @Operation(summary = "알림 발송 이력 조회", description = "20건 고정 커서로 현재 원본 작업 상태를 조회한다. referenceAt은 처리 결과 기록 시각이며 FCM 호출·전달 시각이 아니다. 상태 전이 중 페이지 간 중복·일시적 누락이 가능하다. position은 필수 문자열 enum이며 전체 직군은 ALL, 개별 직군은 기존 8개 값을 반환한다.")
    @ApiResponses(ApiResponse(responseCode = "200"), ApiResponse(responseCode = "400", description = "INVALID_NOTIFICATION_HISTORY_CURSOR"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"), ApiResponse(responseCode = "503", description = "NOTIFICATION_UNAVAILABLE"))
    fun history(@Parameter(description = "이전 응답의 nextCursor") @RequestParam(required = false) cursor: String?): NotificationHistoryPageResponse {
        val page = historyService.list(cursor)
        return NotificationHistoryPageResponse(
            page.items.map { NotificationHistoryItemResponse(it.id, it.content, it.targetRole, AdminNotificationPosition.valueOf(it.position), it.status, it.referenceAt) },
            page.nextCursor,
        )
    }

    @PostMapping
    @Operation(summary = "알림 즉시·예약 발송 접수", description = "Idempotency-Key가 필수다. 발송 기능이 비활성화된 환경에서는 503을 반환한다. position은 모든 targetRole에서 ALL 또는 개별 직군 8개를 받는 필수 non-null 문자열 enum이다. 숫자 ordinal 및 문자열 외 타입은 허용하지 않는다.")
    @ApiResponses(ApiResponse(responseCode = "202"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "409"), ApiResponse(responseCode = "503"))
    fun create(@RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long,
               @Parameter(required = true) @RequestHeader("Idempotency-Key") idempotencyKey: String,
               @RequestBody request: CreateNotificationRequest): ResponseEntity<CreatedNotificationResponse> {
        if (!sendEnabled) throw NotificationUnavailableException()
        val position = request.position.toDomain()
        val created = service.create(CreateNotificationCommand(staffId, idempotencyKey, request.content,
            NotificationAudience(request.targetRole, position), request.scheduledAt?.toInstant()))
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(CreatedNotificationResponse(created.id, created.status, created.scheduledAt))
    }

    @PostMapping("/{notificationId}/cancel")
    @Operation(summary = "대기 예약 취소")
    @ApiResponses(ApiResponse(responseCode = "204"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "404"), ApiResponse(responseCode = "409"), ApiResponse(responseCode = "503"))
    fun cancel(@PathVariable notificationId: Long): ResponseEntity<Void> = when (service.cancel(notificationId)) {
        CancelResult.CANCELED, CancelResult.ALREADY_CANCELED -> ResponseEntity.noContent().build()
        CancelResult.NOT_FOUND -> throw NotificationNotFoundException()
        CancelResult.CONFLICT -> throw NotificationStateConflictException()
    }
}

@RestController
@RequestMapping("/api/users/me/notification-devices")
@Tag(name = "Notification Devices", description = "현재 로그인 세션의 Native FCM 기기 등록")
@SecurityRequirement(name = "userBearerAuth")
class NotificationDeviceController(private val service: NotificationService) {
    @PutMapping("/{installationId}")
    @Operation(summary = "현재 세션 기기 등록·갱신", description = "installationId는 FID이며 전송 대상은 registrationToken이다. 토큰 원문은 응답하지 않는다. APPROVED 또는 PENDING 회원의 현재 유효 세션만 허용하고 REJECTED·Member 없음은 403 MEMBER_APPROVAL_REQUIRED다. 이 예외는 기기 PUT·DELETE에만 적용된다.")
    @ApiResponses(ApiResponse(responseCode = "204"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "409"), ApiResponse(responseCode = "503"))
    fun register(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
                 @RequestAttribute(AUTHENTICATED_SESSION_ID_ATTRIBUTE) sessionId: UUID,
                 @PathVariable installationId: String,
                 @RequestBody request: RegisterNotificationDeviceRequest): ResponseEntity<Void> {
        service.register(DeviceRegistrationCommand(userId, sessionId, installationId, request.platform, request.registrationToken))
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/{installationId}")
    @Operation(summary = "현재 세션 기기 등록 해제", description = "APPROVED 또는 PENDING 회원의 현재 유효 세션만 허용하고 REJECTED·Member 없음은 403 MEMBER_APPROVAL_REQUIRED다. 없는 기기 또는 타인 소유 FID도 204로 응답한다.")
    @ApiResponses(ApiResponse(responseCode = "204"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "503"))
    fun remove(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
               @RequestAttribute(AUTHENTICATED_SESSION_ID_ATTRIBUTE) sessionId: UUID,
               @PathVariable installationId: String): ResponseEntity<Void> {
        service.removeDevice(userId, sessionId, installationId)
        return ResponseEntity.noContent().build()
    }
}

class NotificationUnavailableException : RuntimeException("Notification sending is not enabled.")
class NotificationNotFoundException : RuntimeException("Notification was not found.")
class NotificationStateConflictException : RuntimeException("Notification cannot be canceled.")

@RestControllerAdvice(assignableTypes = [AdminNotificationController::class, NotificationDeviceController::class])
class NotificationExceptionHandler {
    @ExceptionHandler(InvalidNotificationHistoryCursorException::class)
    fun invalidHistoryCursor(error: InvalidNotificationHistoryCursorException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_NOTIFICATION_HISTORY_CURSOR", error.message))

    @ExceptionHandler(HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class)
    fun malformedRequest(request: jakarta.servlet.http.HttpServletRequest): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse(if (request.requestURI.contains("/notification-devices/"))
            "INVALID_NOTIFICATION_DEVICE_REQUEST" else "INVALID_NOTIFICATION_REQUEST", "Notification request is invalid."))

    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(error: IllegalArgumentException, request: jakarta.servlet.http.HttpServletRequest): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse(if (request.requestURI.contains("/notification-devices/"))
            "INVALID_NOTIFICATION_DEVICE_REQUEST" else "INVALID_NOTIFICATION_REQUEST", error.message))

    @ExceptionHandler(NotificationIdempotencyConflictException::class, NotificationStateConflictException::class)
    fun conflict(error: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("NOTIFICATION_CONFLICT", error.message))

    @ExceptionHandler(NotificationDeviceConflictException::class)
    fun deviceConflict(error: NotificationDeviceConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("NOTIFICATION_DEVICE_CONFLICT", error.message))

    @ExceptionHandler(NotificationNotFoundException::class)
    fun notFound(error: NotificationNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("NOTIFICATION_NOT_FOUND", error.message))

    @ExceptionHandler(NotificationSessionInvalidException::class)
    fun unauthorized(error: NotificationSessionInvalidException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_FAILED", error.message))

    @ExceptionHandler(NotificationUnavailableException::class, NotificationStorageException::class,
        NotificationInfrastructureException::class, IllegalStateException::class)
    fun unavailable(error: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("NOTIFICATION_UNAVAILABLE", error.message))
}
