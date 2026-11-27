package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceScoreGenerationConflictException
import backend.yappplus.attendance.application.AttendanceScoreGenerationNotFoundException
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.attendance.application.AttendanceScoreNotEligibleException
import backend.yappplus.attendance.application.AttendanceScoreQueryService
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class MyAttendanceScoreResponse(
    @field:Schema(description = "현재 활동 기수 ID")
    val generationId: Long,
    @field:Schema(description = "0점 하한이 적용된 누적 점수", minimum = "0")
    val totalScore: Int,
    @field:Schema(description = "마감 세션의 출석 횟수", minimum = "0")
    val attendanceCount: Int,
    @field:Schema(description = "마감 세션의 지각 횟수", minimum = "0")
    val lateCount: Int,
    @field:Schema(description = "마감 세션의 결석 횟수", minimum = "0")
    val absentCount: Int,
    @field:Schema(description = "마감 세션의 조퇴 횟수", minimum = "0")
    val earlyLeaveCount: Int,
)

@RestController
@RequestMapping("/api/attendance-scores")
@Tag(name = "User Attendance Score", description = "현재 기수 본인의 확정 출결 점수와 횟수")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceScoreController(private val service: AttendanceScoreQueryService) {
    @GetMapping("/me")
    @Operation(summary = "현재 기수 본인의 누적 출결 점수와 횟수 조회")
    fun mine(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): MyAttendanceScoreResponse =
        service.getMine(UserId(userId)).let { score ->
            MyAttendanceScoreResponse(score.generationId, score.totalScore, score.attendanceCount,
                score.lateCount, score.absentCount, score.earlyLeaveCount)
        }

    @ExceptionHandler(AttendanceScoreNotEligibleException::class)
    fun notEligible(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(ErrorResponse("ATTENDANCE_SCORE_NOT_ELIGIBLE", "Current PLAYER membership is required."))

    @ExceptionHandler(AttendanceScoreGenerationNotFoundException::class)
    fun noGeneration(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("CURRENT_GENERATION_NOT_FOUND", "Current generation was not found."))

    @ExceptionHandler(AttendanceScoreGenerationConflictException::class)
    fun generationConflict(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ACTIVE_GENERATION_CONFLICT", "More than one active generation exists."))

    @ExceptionHandler(AttendanceScoreInconsistentException::class, AttendancePersistenceException::class)
    fun inconsistent(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ErrorResponse("ATTENDANCE_SCORE_INCONSISTENT", "Attendance score cannot be confirmed."))
}
