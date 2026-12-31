package backend.yappplus.notification

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.notification.application.InvalidUserNotificationCursorException
import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.notification.application.UserNotificationListService
import backend.yappplus.notification.application.UserNotificationType
import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.application.NotificationNavigationTarget
import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

data class UserNotificationListItemResponse(
    val id: Long,
    val content: String,
    @field:Schema(description = "논리 발송 시각의 한국 날짜", example = "2026-11-02", format = "date")
    val sentDate: LocalDate,
    @field:Schema(description = "알림 출처", allowableValues = ["GENERAL", "POST", "SESSION_REMINDER", "SETTLEMENT", "IMPROMPTU_SCHEDULE"])
    val type: UserNotificationType,
    @field:Schema(description = "공지 상세 이동용 ID. 일반 알림이면 null", nullable = true)
    val postId: Long?,
    @field:Schema(description = "세션 자동 알림의 이동용 세션 ID. 다른 알림은 null", nullable = true)
    val sessionId: Long?,
    @field:Schema(description = "세션 자동 알림 종류. 다른 알림은 null", nullable = true)
    val reminderKind: SessionReminderKind?,
    @field:Schema(description = "이동 목적지. 신규는 저장된 NOTIFICATION_LIST/HOME/POST_DETAIL/SESSION_SCHEDULE/SETTLEMENT/IMPROMPTU_DETAIL, 과거 일반·공지는 null, 과거 세션은 SESSION_SCHEDULE", nullable = true)
    val navigationTarget: NotificationNavigationTarget?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true,description="정산 알림 이동용 ID") val settlementId:Long?=null,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true,description="정산의 부모 뒤풀이 ID") val afterpartyId:Long?=null,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true,description="정산 알림 제목. 기존source는null") val title:String?=null,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true,description="정산 CREATED/REMINDER. 기존source는null") val settlementKind:String?=null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, description = "번개 일정 알림 이동용 ID")
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val impromptuId: Long? = null,
)
data class UserNotificationListResponse(
    val items: List<UserNotificationListItemResponse>,
    @field:Schema(description = "다음 페이지 커서. 마지막 페이지이면 null", nullable = true)
    val nextCursor: String?,
)

@RestController
@Tag(name = "User Notifications", description = "본인 알림 목록")
@SecurityRequirement(name = "userBearerAuth")
internal class UserNotificationController(private val service: UserNotificationListService) {
    @GetMapping("/api/users/me/notifications")
    @Operation(summary = "본인 알림 목록 조회", description = "일반 알림·새 공지 발행·세션 자동 알림의 본인 수신 기록을 생성 시각·ID 역순으로 20건 조회한다. 날짜는 Asia/Seoul 기준이다. POST는 postId로 기존 공지 상세에 이동한다. SESSION_REMINDER는 sessionId와 reminderKind를 포함한다. 신규 전날 안내는 SESSION_SCHEDULE, 신규 출석 요청은 HOME이며 과거 스냅샷 없는 기록은 SESSION_SCHEDULE이다. 신규 GENERAL은 NOTIFICATION_LIST, 신규 POST는 POST_DETAIL이다. 기존 content는 유지한다. 삭제한 공지 알림은 목록에 남고 상세는 404다. 기기·푸시 결과와 무관하게 표시한다. SETTLEMENT는 settlementId/afterpartyId와 navigationTarget=SETTLEMENT를 제공한다. 정산자 탈퇴 시 복사된 이름 문구를 비식별화하고 상세는404다. IMPROMPTU_SCHEDULE은 impromptuId와 IMPROMPTU_DETAIL을 포함한다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = UserNotificationListResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_USER_NOTIFICATION_CURSOR", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "NOTIFICATION_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    fun find(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "이전 응답의 nextCursor") @RequestParam(required = false) cursor: String?,
    ): UserNotificationListResponse {
        val result = service.find(userId, cursor)
        return UserNotificationListResponse(result.items.map { UserNotificationListItemResponse(it.id, it.content, it.sentDate, it.type, it.postId, it.sessionId, it.reminderKind, it.navigationTarget ?: when(it.type) { UserNotificationType.SESSION_REMINDER -> NotificationNavigationTarget.SESSION_SCHEDULE; UserNotificationType.SETTLEMENT -> NotificationNavigationTarget.SETTLEMENT; else -> null }, it.settlementId,it.afterpartyId,it.title,it.settlementKind,it.impromptuId) }, result.nextCursor)
    }

    @ExceptionHandler(InvalidUserNotificationCursorException::class)
    fun invalidCursor(error: InvalidUserNotificationCursorException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_USER_NOTIFICATION_CURSOR", error.message))

    @ExceptionHandler(NotificationStorageException::class)
    fun unavailable(error: NotificationStorageException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("NOTIFICATION_UNAVAILABLE", error.message))
}
