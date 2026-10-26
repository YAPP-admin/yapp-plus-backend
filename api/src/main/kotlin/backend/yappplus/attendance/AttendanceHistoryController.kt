package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceHistoryView
import backend.yappplus.attendance.application.FindAttendanceHistoryUseCase
import backend.yappplus.attendance.application.InvalidAttendanceHistoryCursorException
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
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

data class AttendanceHistoryResponse(
    val summary: AttendanceHistorySummaryResponse,
    val items: List<AttendanceHistoryItemResponse>,
    @field:Schema(description = "다음 페이지 cursor. 마지막 페이지이면 null", nullable = true)
    val nextCursor: String?,
)

data class AttendanceHistorySummaryResponse(val totalSessionCount: Int, val startedSessionCount: Int)
data class AttendanceHistoryItemResponse(
    val sessionId: Long,
    val sessionName: String,
    @field:Schema(allowableValues = ["UNDECIDED", "PRESENT", "LATE", "EARLY_LEAVE", "LATE_AND_EARLY_LEAVE", "ABSENT", "EXCUSED_ABSENCE"])
    val attendanceStatus: String,
    @field:Schema(description = "TEAM의 최신 사진 판정. REGULAR이면 null", nullable = true,
        allowableValues = ["NOT_SUBMITTED", "NOT_SELECTED", "PENDING", "APPROVED", "REJECTED"])
    val staffDecisionStatus: String?,
)

@RestController
@Tag(name = "User Attendance", description = "현재 기수 본인 출결 조회")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceHistoryController(private val useCase: FindAttendanceHistoryUseCase) {
    @Operation(summary = "현재 기수 본인 출석 이력과 세션 진행 요약 조회",
        description = "현재 기수 PLAYER의 시작된 세션만 최신순으로 조회한다. 현재 기수 또는 PLAYER 자격이 없으면 빈 이력과 0/0 요약을 반환한다. 수동 PRESENT 정정이어도 지각·조퇴 시각이 모두 남아 있으면 LATE_AND_EARLY_LEAVE로 표시한다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = AttendanceHistoryResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_ATTENDANCE_HISTORY_CURSOR", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "ACTIVE_GENERATION_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    @GetMapping("/api/attendance-history")
    fun find(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestParam(required = false) cursor: String?,
    ): AttendanceHistoryResponse = useCase.find(UserId(userId), cursor).toResponse()

    @ExceptionHandler(InvalidAttendanceHistoryCursorException::class)
    fun invalidCursor(exception: InvalidAttendanceHistoryCursorException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_HISTORY_CURSOR", exception.message))

    @ExceptionHandler(ActiveGenerationConflictException::class)
    fun activeGenerationConflict(exception: ActiveGenerationConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("ACTIVE_GENERATION_CONFLICT", exception.message))
}

private fun AttendanceHistoryView.toResponse() = AttendanceHistoryResponse(
    AttendanceHistorySummaryResponse(summary.totalSessionCount, summary.startedSessionCount),
    items.map { AttendanceHistoryItemResponse(it.sessionId, it.sessionName, it.attendanceStatus.name, it.staffDecisionStatus?.name) },
    nextCursor,
)
