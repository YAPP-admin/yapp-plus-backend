package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AdminAttendanceService
import backend.yappplus.member.RequiresGenerationAuthority
import backend.yappplus.member.STAFF_USER_ID_ATTRIBUTE
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import backend.yappplus.attendance.AttendancePresenceStatus
import io.swagger.v3.oas.annotations.Operation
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
data class OverrideAttendanceRequest(val status: AttendancePresenceStatus, val reason: String? = null, val earlyLeaveAt: Instant? = null)
data class BadgeRequest(val enabled: Boolean)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "어드민 세션 출석 운영·마감")
@SecurityRequirement(name = "bearerAuth")
@RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_SENSITIVE_READ)
internal class AdminAttendanceController(private val service: AdminAttendanceService) {
    @GetMapping
    @Operation(summary = "세션 출석 현황 조회")
    fun list(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestParam cursor: Long?, @RequestParam(defaultValue = "20") size: Int) =
        service.list(GenerationId(generationId), sessionId, cursor, size).let { AdminAttendanceListResponse(it.items, it.nextCursor) }

    @PatchMapping("/{membershipId}")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    fun override(@PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actor: Long, @RequestBody request: OverrideAttendanceRequest) =
        service.overrideStatus(sessionId, MembershipId(membershipId), request.status, request.reason, request.earlyLeaveAt, UserId(actor))

    @PatchMapping("/{membershipId}/badge")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    fun badge(@PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actor: Long, @RequestBody request: BadgeRequest) =
        service.toggleBadge(sessionId, MembershipId(membershipId), request.enabled, UserId(actor))

    @PostMapping("/close")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    fun close(@PathVariable sessionId: Long, @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actor: Long) = service.close(sessionId, UserId(actor))

    @PostMapping("/close/cancel")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    fun cancel(@PathVariable sessionId: Long, @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actor: Long) = service.cancelClose(sessionId, UserId(actor))
}
