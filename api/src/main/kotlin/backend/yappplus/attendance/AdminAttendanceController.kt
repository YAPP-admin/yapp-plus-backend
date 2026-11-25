package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AdminAttendanceService
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.TeamPhotoPendingException
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.attendance.AttendancePresenceStatus
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class AdminAttendanceListResponse(val items: List<AdminAttendanceRow>, val nextCursor: Long?)
data class OverrideAttendanceRequest(
    @field:Schema(description = "운영진 최종 상태. EARLY_LEAVE는 실제 조퇴 시간 기준, EARLY_LEAVE_ONE_HOUR/THREE_HOUR는 선택한 1시간/3시간 감점 구간을 우선 적용한다.", requiredMode = Schema.RequiredMode.REQUIRED)
    val status: AttendancePresenceStatus,
    val reason: String? = null,
    @field:Schema(description = "실제 도착 시각. 출석·지각·조퇴 상태는 요청 또는 기존 기록에 필요하다.", nullable = true)
    val checkedInAt: Instant? = null,
    @field:Schema(description = "실제 퇴장 시각. 세 조퇴 상태 모두 요청 또는 기존 기록에 필요하며 조퇴 보고의 선행 여부는 이 실제 시각으로 판단한다.", nullable = true)
    val earlyLeaveAt: Instant? = null,
)
data class BadgeRequest(val enabled: Boolean)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "어드민 세션 출석 운영·마감")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceController(private val service: AdminAttendanceService) {
    @GetMapping
    @Operation(summary = "세션 출석 현황 조회", description = "status는 저장된 운영진 정정 상태를 그대로 반환한다. 명시 조퇴 구간도 EARLY_LEAVE_ONE_HOUR 또는 EARLY_LEAVE_THREE_HOUR로 구분하며 scoreDelta는 마감 전 예상 감점, 마감 후 확정 감점이다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "PLAYER 출석 목록. nextCursor는 추가 페이지가 있을 때 마지막 반환 membershipId이며 마지막 페이지에서는 null이다."),
        ApiResponse(responseCode = "400", description = "INVALID_ATTENDANCE_REQUEST. size는 양수여야 한다.", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED. Staff 인증 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "ATTENDANCE_SESSION_NOT_FOUND. 기수에 속한 유효한 세션이 없음", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE. 출석 저장소 조회 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun list(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
        @Parameter(description = "이전 응답 nextCursor. 생략하면 첫 페이지이며 이 ID보다 큰 membershipId부터 조회한다.")
        @RequestParam cursor: Long?,
        @Parameter(description = "페이지 크기. 기본 20이며 양수여야 한다.", schema = Schema(minimum = "1", defaultValue = "20"))
        @RequestParam(defaultValue = "20") size: Int,
    ) =
        service.list(GenerationId(generationId), sessionId, cursor, size).let { AdminAttendanceListResponse(it.items, it.nextCursor) }

    @Operation(summary = "회원 출결 상태 정정", description = "실제 도착·퇴장 시각은 보존하며 명시 조퇴 상태는 운영진이 선택한 감점 구간을 우선한다. 조퇴 보고가 실제 퇴장 전에 제출되었으면 일반 감점을 적용한다. 기존 EARLY_LEAVE는 실제 시간 기반이고, 지각이 함께 있으면 합산한다. 마감된 기록도 정정 후 점수를 다시 계산한다.")
    @PatchMapping("/{membershipId}")
    fun override(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long, @RequestBody request: OverrideAttendanceRequest) =
        service.overrideStatus(GenerationId(generationId), sessionId, MembershipId(membershipId), request.status, request.reason, request.checkedInAt, request.earlyLeaveAt, StaffId(actor))

    @PatchMapping("/{membershipId}/badge")
    fun badge(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long, @RequestBody request: BadgeRequest) =
        service.toggleBadge(GenerationId(generationId), sessionId, MembershipId(membershipId), request.enabled, StaffId(actor))

    @PostMapping("/close")
    fun close(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long) = service.close(GenerationId(generationId), sessionId, StaffId(actor))

    @PostMapping("/close/cancel")
    fun cancel(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long) = service.cancelClose(GenerationId(generationId), sessionId, StaffId(actor))

    @ExceptionHandler(AttendanceSessionNotFoundException::class)
    fun sessionNotFound(exception: AttendanceSessionNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(TeamPhotoPendingException::class)
    fun teamPhotoPending(exception: TeamPhotoPendingException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("TEAM_ATTENDANCE_PENDING", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_REQUEST", exception.message))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun persistence(exception: AttendancePersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}
