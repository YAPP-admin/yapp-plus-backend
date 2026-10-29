package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceStatisticsDetail
import backend.yappplus.attendance.application.AdminAttendanceStatisticsGenerationNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMembershipNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsRow
import backend.yappplus.attendance.application.AdminAttendanceStatisticsService
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class AdminAttendanceStatisticsListResponse(val items: List<AdminAttendanceStatisticsItemResponse>)
data class AdminAttendanceStatisticsItemResponse(
    val membershipId: Long,
    val name: String,
    val generationNumber: Int,
    val position: Position?,
    @field:Schema(description = "PLAYER 활동 이력이 없으면 null, 그 외에는 0점 하한을 적용한 마감 확정 점수", nullable = true)
    val totalScore: Int?,
    val attendanceCount: Int,
    val lateCount: Int,
    val absentCount: Int,
    val earlyLeaveCount: Int,
)
data class AdminAttendanceDeductionResponse(
    val sessionId: Long,
    val sessionName: String,
    val status: AttendanceScoreIncidentType,
    @field:Schema(description = "총점의 0점 하한과 무관한 사건 원 감점값", maximum = "-1")
    val delta: Int,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
)
data class AdminAttendanceStatisticsDetailResponse(
    val membershipId: Long,
    val name: String,
    val generationNumber: Int,
    val position: Position?,
    @field:Schema(nullable = true)
    val totalScore: Int?,
    val deductions: List<AdminAttendanceDeductionResponse>,
)

@RestController
@RequestMapping("/api/admin/generations/{generationId}")
@Tag(name = "Admin Attendance Statistics", description = "기수·회원별 마감 확정 출석 통계")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceStatisticsController(private val service: AdminAttendanceStatisticsService) {
    @GetMapping("/attendance-statistics")
    @Operation(summary = "기수별 출석 통계 조회", description = "승인된 비탈퇴 회원 전체 또는 일치 Position을 페이지 없이 조회한다. 현재 저장된 마감 감점만 반영한다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공. 승인 회원이 없으면 items는 빈 배열"),
        ApiResponse(responseCode = "400", description = "INVALID_REQUEST: Position 오류"),
        ApiResponse(responseCode = "401", description = "Staff 인증 실패"),
        ApiResponse(responseCode = "404", description = "GENERATION_NOT_FOUND"),
        ApiResponse(responseCode = "500", description = "ATTENDANCE_SCORE_INCONSISTENT"),
        ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE"),
    ])
    fun list(@PathVariable generationId: Long,
             @Parameter(
                 description = "전체 조회 시 생략. PM, DESIGN, WEB, MOBILE, ANDROID, IOS, SERVER, AI_NATIVE 중 한 값",
                 schema = Schema(type = "string", allowableValues = ["PM", "DESIGN", "WEB", "MOBILE", "ANDROID", "IOS", "SERVER", "AI_NATIVE"]),
             )
             @RequestParam(required = false) position: String?): AdminAttendanceStatisticsListResponse {
        val parsedPosition = position?.let { Position.valueOf(it) }
        return AdminAttendanceStatisticsListResponse(service.list(generationId, parsedPosition).map(AdminAttendanceStatisticsRow::toResponse))
    }

    @GetMapping("/memberships/{membershipId}/attendance-statistics")
    @Operation(summary = "회원별 확정 감점 사건 조회", description = "한 기수 소속의 현재 확정 총점과 마감 세션별 지각·조퇴·결석 감점을 사건 단위로 조회한다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공"),
        ApiResponse(responseCode = "401", description = "Staff 인증 실패"),
        ApiResponse(responseCode = "404", description = "GENERATION_NOT_FOUND 또는 MEMBERSHIP_NOT_FOUND"),
        ApiResponse(responseCode = "500", description = "ATTENDANCE_SCORE_INCONSISTENT"),
        ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE"),
    ])
    fun detail(@PathVariable generationId: Long, @PathVariable membershipId: Long): AdminAttendanceStatisticsDetailResponse =
        service.detail(generationId, membershipId).toResponse()

    @ExceptionHandler(AdminAttendanceStatisticsGenerationNotFoundException::class)
    fun generationNotFound(exception: AdminAttendanceStatisticsGenerationNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(AdminAttendanceStatisticsMembershipNotFoundException::class)
    fun membershipNotFound(exception: AdminAttendanceStatisticsMembershipNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("MEMBERSHIP_NOT_FOUND", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_REQUEST", exception.message))

    @ExceptionHandler(AttendanceScoreInconsistentException::class)
    fun inconsistent(exception: AttendanceScoreInconsistentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("ATTENDANCE_SCORE_INCONSISTENT", exception.message))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun unavailable(exception: AttendancePersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}

private fun AdminAttendanceStatisticsRow.toResponse() = AdminAttendanceStatisticsItemResponse(
    membershipId, name, generationNumber, position, totalScore, attendanceCount, lateCount, absentCount, earlyLeaveCount,
)

private fun AdminAttendanceStatisticsDetail.toResponse() = AdminAttendanceStatisticsDetailResponse(
    membershipId, name, generationNumber, position, totalScore,
    deductions.map { AdminAttendanceDeductionResponse(it.sessionId, it.sessionName, it.status, it.delta, it.checkedInAt, it.earlyLeaveAt) },
)
