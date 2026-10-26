package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AdminAttendanceService
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.TeamPhotoPendingException
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.attendance.AttendancePresenceStatus
import io.swagger.v3.oas.annotations.Operation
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
data class OverrideAttendanceRequest(val status: AttendancePresenceStatus, val reason: String? = null, val checkedInAt: Instant? = null, val earlyLeaveAt: Instant? = null)
data class BadgeRequest(val enabled: Boolean)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "어드민 세션 출석 운영·마감")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceController(private val service: AdminAttendanceService) {
    @GetMapping
    @Operation(summary = "세션 출석 현황 조회")
    fun list(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestParam cursor: Long?, @RequestParam(defaultValue = "20") size: Int) =
        service.list(GenerationId(generationId), sessionId, cursor, size).let { AdminAttendanceListResponse(it.items, it.nextCursor) }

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
}
