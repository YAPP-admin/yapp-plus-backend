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
    @field:Schema(description = "선택 입력 실제 도착 시각. null 또는 생략은 기존 시각을 유지하며, 시각 없이 상태만 정정할 수 있다. 서버가 시각을 합성하지 않는다.", nullable = true)
    val checkedInAt: Instant? = null,
    @field:Schema(description = "선택 입력 실제 퇴장 시각. null 또는 생략은 기존 값을 유지한다. 실제 시각이 없으면 동종 보고가 세션 시작 전인지 판단한다.", nullable = true)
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

    @Operation(summary = "회원 출결 상태 정정", description = "시각 없이 상태만 정정할 수 있다. 새 정정은 선택한 상태 한 종류만 감점하고 명시 지각·조퇴 구간을 우선하며 보존된 다른 사건은 추가 감점하지 않는다. 실제 시각이 있으면 동종 최신 보고가 그보다 엄격히 앞설 때, 없으면 세션 시작보다 엄격히 앞설 때 일반 감점이다. 결석 보고의 48시간 기준은 유지한다. 기존 EARLY_LEAVE는 퇴장 시각이 없으면 1시간, 있으면 실제 구간을 적용한다. null·생략은 이전 실제 시각을 유지하며 허위 시각을 만들지 않는다. 이전 상태·시각·규칙 버전은 감사 이력에 남기며 기존 마감 점수는 소급 재계산하지 않는다. 마감된 기록을 새로 정정하면 그 기록만 새 규칙으로 즉시 재계산한다. 마감 후 UNDECIDED는 허용하지 않는다.")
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
