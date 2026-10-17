package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceAlreadyStartedException
import backend.yappplus.attendance.application.AttendanceCodeReissueUnavailableException
import backend.yappplus.attendance.application.AttendanceCodeStateUpdateFailedException
import backend.yappplus.attendance.application.AttendanceCodeStatus
import backend.yappplus.attendance.application.AttendanceCodeView
import backend.yappplus.attendance.application.AttendanceNotStartedException
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.GetAttendanceCodeCommand
import backend.yappplus.attendance.application.GetAttendanceCodeUseCase
import backend.yappplus.attendance.application.ReissueAttendanceCodeCommand
import backend.yappplus.attendance.application.ReissueAttendanceCodeUseCase
import backend.yappplus.attendance.application.StartAttendanceCommand
import backend.yappplus.attendance.application.StartAttendanceUseCase
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.RequiresGenerationAuthority
import backend.yappplus.member.STAFF_USER_ID_ATTRIBUTE
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import backend.yappplus.session.SessionId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class AttendanceCodeResponse(
    val status: AttendanceCodeStatus,
    val code: Int?,
    val revision: Long?,
    val issuedAt: Instant?,
    val issuedByUserId: Long?,
)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code")
@Tag(name = "Admin Attendance Code", description = "세션 출석 코드 발급·조회·재발급")
@SecurityRequirement(name = "bearerAuth")
internal class AttendanceCodeController(
    private val startAttendance: StartAttendanceUseCase,
    private val getAttendanceCode: GetAttendanceCodeUseCase,
    private val reissueAttendanceCode: ReissueAttendanceCodeUseCase,
) {
    @PostMapping
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "세션 출석 코드 발급 및 출석 대상 생성")
    fun start(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) userId: Long,
    ): AttendanceCodeResponse = startAttendance.startAttendance(
        StartAttendanceCommand(SessionId(sessionId), UserId(userId), GenerationId(generationId)),
    ).let { AttendanceCodeResponse(AttendanceCodeStatus.ISSUED, it.code.value, it.revision, it.issuedAt, userId) }

    @GetMapping
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_SENSITIVE_READ)
    @Operation(summary = "세션 현재 출석 코드 조회")
    fun get(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
    ): AttendanceCodeResponse = getAttendanceCode.getAttendanceCode(
        GetAttendanceCodeCommand(SessionId(sessionId), GenerationId(generationId)),
    ).toResponse()

    @PostMapping("/reissue")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "세션 출석 코드 재발급")
    fun reissue(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) userId: Long,
    ): AttendanceCodeResponse = reissueAttendanceCode.reissueAttendanceCode(
        ReissueAttendanceCodeCommand(SessionId(sessionId), UserId(userId), GenerationId(generationId)),
    ).let { AttendanceCodeResponse(AttendanceCodeStatus.ISSUED, it.code.value, it.revision, it.issuedAt, userId) }

    @ExceptionHandler(AttendanceSessionNotFoundException::class)
    fun notFound(exception: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(AttendanceAlreadyStartedException::class, AttendanceCodeReissueUnavailableException::class)
    fun conflict(exception: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_CODE_CONFLICT", exception.message))

    @ExceptionHandler(AttendanceNotStartedException::class)
    fun notStarted(exception: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_CODE_NOT_ISSUED", exception.message))

    @ExceptionHandler(AttendanceCodeStateUpdateFailedException::class)
    fun updateFailed(exception: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_CODE_UPDATE_FAILED", exception.message))
}

private fun AttendanceCodeView.toResponse() = AttendanceCodeResponse(
    status = status,
    code = code?.value,
    revision = revision,
    issuedAt = issuedAt,
    issuedByUserId = issuedByUserId?.value,
)
