package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceDetailService
import backend.yappplus.attendance.application.AttendanceDetailEvent
import backend.yappplus.attendance.application.AttendanceDetailEventType
import backend.yappplus.attendance.application.AttendanceDetailLatestReport
import backend.yappplus.attendance.application.AttendanceDetailNotFoundException
import backend.yappplus.attendance.application.AttendanceDetailSummary
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.InvalidAttendanceDetailCursorException
import backend.yappplus.attendance.application.TeamPhotoDecision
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
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant

data class AdminAttendanceDetailLatestReportResponse(val type: AttendanceReportRequestType, val reason: String?, val submittedAt: Instant, val types: List<AttendanceReportRequestType>)
data class AdminAttendanceDetailSummaryResponse(
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val latestReport: AdminAttendanceDetailLatestReportResponse?,
    val rawAttendanceStatus: AttendancePresenceStatus?,
    val badgeDistributed: Boolean,
    val badgeDistributedAt: Instant?,
    @field:Schema(description = "레거시 호환용 저장 선택 코드 목록")
    val selectedStatuses: Set<String>,
    val effectiveStatus: AttendanceDisplayStatus?,
    val correctedAt: Instant?,
)
data class AdminAttendanceDetailEventResponse(
    val eventId: Long,
    val type: AttendanceDetailEventType,
    val occurredAt: Instant,
    val legacy: Boolean,
    @field:Schema(nullable = true, description = "보고 사건에서만 LATE|EARLY_LEAVE|ABSENT")
    val reportType: AttendanceReportRequestType?,
    val reason: String?,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
    val previousStatus: AttendancePresenceStatus?,
    val nextStatus: AttendancePresenceStatus?,
    val badgeDistributed: Boolean?,
    val photoId: Long?,
    @field:Schema(nullable = true, description = "TEAM 사진 판단에서만 APPROVED|REJECTED")
    val photoDecision: TeamPhotoDecision?,
    val photoSelected: Boolean?,
    val applied: Boolean?,
    val actorStaffId: Long?,
    val previousSelectedStatuses: Set<String>,
    val nextSelectedStatuses: Set<String>,
    val automaticPhotoDecision: Boolean,
)
data class AdminAttendanceDetailResponse(
    val summary: AdminAttendanceDetailSummaryResponse,
    val items: List<AdminAttendanceDetailEventResponse>,
    @field:Schema(nullable = true, description = "다음 페이지 커서. 더 없으면 null")
    val nextCursor: String?,
)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "운영진 출결 관리")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceDetailController(private val service: AdminAttendanceDetailService) {
    @GetMapping("/{membershipId}")
    @Operation(summary = "세션별 회원 출결 상세·사건 이력 조회", description = "동일 기수 소속의 현재 원출결·최신 보고와 발생 사건 20건을 조회한다. 탈퇴자는 일반 상세에서 제외한다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_ATTENDANCE_DETAIL_CURSOR 또는 INVALID_ATTENDANCE_REQUEST"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "404", description = "ATTENDANCE_DETAIL_NOT_FOUND"),
        ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE"),
    ])
    fun get(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long,
            @Parameter(description = "직전 응답의 nextCursor. 생략 시 첫 20건", schema = Schema(type = "string", maxLength = 512))
            @RequestParam(required = false) cursor: String?): AdminAttendanceDetailResponse {
        val page = service.get(generationId, sessionId, membershipId, cursor)
        return AdminAttendanceDetailResponse(page.summary.toResponse(), page.items.map(AttendanceDetailEvent::toResponse), page.nextCursor)
    }

    @ExceptionHandler(InvalidAttendanceDetailCursorException::class)
    fun invalid(exception: InvalidAttendanceDetailCursorException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_DETAIL_CURSOR", exception.message))

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun invalidPath(exception: MethodArgumentTypeMismatchException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_REQUEST", "출결 상세 경로 ID가 올바르지 않습니다."))

    @ExceptionHandler(AttendanceDetailNotFoundException::class)
    fun notFound(exception: AttendanceDetailNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("ATTENDANCE_DETAIL_NOT_FOUND", exception.message))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun unavailable(exception: AttendancePersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}

private fun AttendanceDetailLatestReport.toResponse() = AdminAttendanceDetailLatestReportResponse(
    AttendanceReportRequestType.valueOf(type), reason, submittedAt, types.map(AttendanceReportRequestType::valueOf),
)
private fun AttendanceDetailSummary.toResponse() = AdminAttendanceDetailSummaryResponse(
    membershipId, name, position, latestReport?.toResponse(), rawAttendanceStatus, badgeDistributed, badgeDistributedAt,
    selectedStatuses.map(StaffAttendanceSelection::legacyCode).toSet(), effectiveStatus, correctedAt,
)
private fun AttendanceDetailEvent.toResponse() = AdminAttendanceDetailEventResponse(
    eventId, type, occurredAt, legacy, reportType?.let(AttendanceReportRequestType::valueOf), reason, checkedInAt, earlyLeaveAt,
    previousStatus, nextStatus, badgeDistributed, photoId, photoDecision?.let(TeamPhotoDecision::valueOf), photoSelected, applied, actorStaffId,
    previousSelectedStatuses.map(StaffAttendanceSelection::legacyCode).toSet(),
    nextSelectedStatuses.map(StaffAttendanceSelection::legacyCode).toSet(), automaticPhotoDecision,
)
