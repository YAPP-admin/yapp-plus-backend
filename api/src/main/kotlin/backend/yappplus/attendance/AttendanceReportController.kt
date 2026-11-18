package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.SubmitAttendanceReportCommand
import backend.yappplus.attendance.application.SubmitAttendanceReportUseCase
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.http.converter.HttpMessageNotReadableException

enum class AttendanceReportRequestType { LATE, EARLY_LEAVE, ABSENT }
data class SubmitAttendanceReportRequest(val type: AttendanceReportRequestType, val reason: String? = null)
data class AttendanceReportResponse(val sessionId: Long, val submittedAt: java.time.Instant)

@RestController
@RequestMapping("/api/attendance-reports")
@Tag(name = "User Attendance Reports", description = "사용자 사전 출결 보고")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceReportController(
    private val submit: SubmitAttendanceReportUseCase,
) {
    @PostMapping
    @Operation(
        summary = "이번 주 세션 사전 출결 보고",
        description = "지각·조퇴·결석 보고는 서버 DB 시각이 세션 시작 시각보다 이전이고 출석 미마감일 때만 접수한다. " +
            "시작 정각부터 또는 조기 마감 후에는 409 ATTENDANCE_REPORT_UNAVAILABLE이다. " +
            "토요일 종료 시각까지는 당일 세션을 대상으로 하므로 시작 이후 요청을 다음 주로 넘기지 않는다. 종료 후에만 다음 토요일로 연결한다. " +
            "결석 보고 접수 기한과 감점 인정은 별개이며, 일반 결석 감점은 시작 48시간 전까지 제출한 보고만 인정한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "보고 제출 성공"),
            ApiResponse(responseCode = "409", description = "ATTENDANCE_REPORT_UNAVAILABLE, ATTENDANCE_REPORT_SESSION_CONFLICT 또는 ATTENDANCE_REPORT_SESSION_CHANGED"),
        ],
    )
    fun submit(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody request: SubmitAttendanceReportRequest,
    ): AttendanceReportResponse = submit.submitAttendanceReport(
        SubmitAttendanceReportCommand(UserId(userId), AttendanceReportType.valueOf(request.type.name), request.reason),
    ).let { AttendanceReportResponse(it.sessionId.value, it.submittedAt) }

    @ExceptionHandler(AttendanceReportSessionNotFoundException::class)
    fun missing(exception: RuntimeException) = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(AttendanceReportNotEligibleException::class)
    fun forbidden(exception: RuntimeException) = ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(ErrorResponse("ATTENDANCE_REPORT_NOT_ELIGIBLE", exception.message))

    @ExceptionHandler(AttendanceReportBlockedByCodeAuthenticationException::class, AttendanceReportWindowClosedException::class)
    fun conflict(exception: RuntimeException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_UNAVAILABLE", exception.message))

    @ExceptionHandler(AttendanceReportSessionConflictException::class)
    fun sessionConflict(exception: AttendanceReportSessionConflictException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_SESSION_CONFLICT", exception.message))

    @ExceptionHandler(AttendanceReportSessionChangedException::class)
    fun sessionChanged(exception: AttendanceReportSessionChangedException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_SESSION_CHANGED", exception.message))

    @ExceptionHandler(IllegalArgumentException::class, HttpMessageNotReadableException::class)
    fun invalidRequest(exception: Exception) = ResponseEntity.badRequest()
        .body(ErrorResponse("INVALID_ATTENDANCE_REPORT", exception.message))
}
