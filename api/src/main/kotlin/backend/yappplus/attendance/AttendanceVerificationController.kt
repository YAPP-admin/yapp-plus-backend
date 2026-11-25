package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceNotStartedException
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceUnavailableException
import backend.yappplus.attendance.application.AttendanceVerificationWindowClosedException
import backend.yappplus.attendance.application.InvalidAttendanceCodeException
import backend.yappplus.attendance.application.VerifyAttendanceCodeCommand
import backend.yappplus.attendance.application.VerifyAttendanceCodeUseCase
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.session.SessionId
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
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

data class VerifyAttendanceCodeRequest(val sessionId: Long, val code: Int)
data class VerifyAttendanceCodeResponse(val verified: Boolean, val checkedInAt: java.time.Instant)

@RestController
@RequestMapping("/api/attendance-verifications")
@Tag(name = "User Attendance Verification", description = "사용자 4자리 출석 코드 인증")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceVerificationController(
    private val verify: VerifyAttendanceCodeUseCase,
) {
    @PostMapping
    @Operation(summary = "출석 4자리 코드 인증")
    fun verify(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody request: VerifyAttendanceCodeRequest,
    ): VerifyAttendanceCodeResponse = verify.verifyAttendanceCode(
        VerifyAttendanceCodeCommand(SessionId(request.sessionId), backend.yappplus.user.MembershipId(1), AttendanceCode(request.code), UserId(userId)),
    ).let { VerifyAttendanceCodeResponse(true, it.checkedInAt) }

    @ExceptionHandler(AttendanceSessionNotFoundException::class, AttendanceNotStartedException::class)
    fun notFound(exception: RuntimeException) = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(InvalidAttendanceCodeException::class)
    fun invalidCode(exception: RuntimeException) = ResponseEntity.badRequest()
        .body(ErrorResponse("INVALID_ATTENDANCE_CODE", exception.message))

    @ExceptionHandler(AttendanceUnavailableException::class, AttendanceVerificationWindowClosedException::class)
    fun unavailable(exception: RuntimeException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))

    @ExceptionHandler(backend.yappplus.attendance.application.AttendancePersistenceException::class)
    fun persistence(exception: backend.yappplus.attendance.application.AttendancePersistenceException) =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}
