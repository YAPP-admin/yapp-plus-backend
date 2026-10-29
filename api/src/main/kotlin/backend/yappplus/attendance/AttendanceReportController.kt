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
    @Operation(summary = "이번 주 세션 사전 출결 보고")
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
