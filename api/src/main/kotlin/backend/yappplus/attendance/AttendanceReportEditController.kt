package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportNotFoundException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.EditAttendanceReportCommand
import backend.yappplus.attendance.application.EditAttendanceReportUseCase
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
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
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.databind.JsonNode

@RestController
@Tag(name = "User Attendance Reports", description = "사용자 사전 출결 보고")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceReportEditController(private val edit: EditAttendanceReportUseCase) {
    @PutMapping("/api/attendance-reports/{reportId}")
    @Operation(
        summary = "본인 사전 출결 보고 전체 수정",
        description = "보고 ID에 연결된 원래 세션에서 본인 PLAYER의 현재 보고를 교체한다. 세션 시작 전이고 출석 미마감이어야 한다. " +
            "지각·조퇴만 복수 선택할 수 있고 사유 하나를 공유한다. 실제 변경 시 최종 보고 시각을 갱신하며, 같은 내용은 기존 시각을 유지한다. " +
            "감점은 현재 보고의 최종 시각으로 판정하며 결석의 48시간 기준을 유지한다.",
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "수정 결과"),
        ApiResponse(responseCode = "400", description = "INVALID_ATTENDANCE_REPORT"),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED|ATTENDANCE_REPORT_NOT_ELIGIBLE"),
        ApiResponse(responseCode = "404", description = "ATTENDANCE_REPORT_NOT_FOUND"),
        ApiResponse(responseCode = "409", description = "ATTENDANCE_REPORT_UNAVAILABLE"),
        ApiResponse(responseCode = "503", description = "MEMBER_APPROVAL_CHECK_UNAVAILABLE|ATTENDANCE_UNAVAILABLE"),
    ])
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
        content = [Content(schema = Schema(implementation = SubmitAttendanceReportRequest::class))])
    fun replace(
        @PathVariable reportId: Long,
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody body: JsonNode,
    ): AttendanceReportResponse {
        val selection = parseAttendanceReportSelection(body)
        return edit.edit(EditAttendanceReportCommand(UserId(userId), reportId, selection)).let {
            AttendanceReportResponse(it.sessionId, it.submittedAt, it.reportId)
        }
    }

    @ExceptionHandler(AttendanceReportNotFoundException::class)
    fun missing(ex: AttendanceReportNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_REPORT_NOT_FOUND", ex.message))

    @ExceptionHandler(AttendanceReportNotEligibleException::class)
    fun forbidden(ex: AttendanceReportNotEligibleException) = ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(ErrorResponse("ATTENDANCE_REPORT_NOT_ELIGIBLE", ex.message))

    @ExceptionHandler(AttendanceReportWindowClosedException::class, AttendanceReportBlockedByCodeAuthenticationException::class)
    fun conflict(ex: RuntimeException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_UNAVAILABLE", ex.message))

    @ExceptionHandler(IllegalArgumentException::class, HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = ResponseEntity.badRequest()
        .body(ErrorResponse("INVALID_ATTENDANCE_REPORT", "출결 보고 요청이 올바르지 않습니다."))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun persistence(ex: AttendancePersistenceException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse("ATTENDANCE_UNAVAILABLE", ex.message))
}
