package backend.yappplus.attendance

import backend.yappplus.attendance.application.ClosedAttendanceCorrectionException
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
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatus
import org.springframework.http.converter.HttpMessageNotReadableException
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
import tools.jackson.databind.JsonNode

data class AdminAttendanceListResponse(val items: List<AdminAttendanceRow>, val nextCursor: Long?)
enum class AdminAttendanceSelectionRequest {
    UNDECIDED, PRESENT, LATE, EARLY_LEAVE, ABSENT, EXCUSED_ABSENCE;

    companion object {
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun fromJson(value: JsonNode): AdminAttendanceSelectionRequest {
            require(value.isString) { "Attendance status must be a string." }
            return valueOf(value.stringValue())
        }
    }
}

data class OverrideAttendanceRequest(
    @field:Schema(description = "운영진 최종 상태 전체. 지각 LATE와 조퇴 EARLY_LEAVE만 함께 선택할 수 있다.")
    @field:JsonSetter(nulls = Nulls.FAIL, contentNulls = Nulls.FAIL)
    val statuses: List<AdminAttendanceSelectionRequest>? = null,
    @field:Schema(description = "단일 상태 호환 입력. statuses와 함께 보내지 않는다.", deprecated = true)
    @field:JsonSetter(nulls = Nulls.FAIL)
    val status: AdminAttendanceSelectionRequest? = null,
    val reason: String? = null,
    @field:Schema(description = "선택 입력 실제 도착 시각. null 또는 생략은 기존 시각을 유지하며, 시각 없이 상태만 정정할 수 있다. 서버가 시각을 합성하지 않는다.", nullable = true)
    val checkedInAt: Instant? = null,
    @field:Schema(description = "선택 입력 실제 퇴장 시각. null 또는 생략은 기존 값을 유지한다. 감점에는 운영진 정정 시각을 사용한다.", nullable = true)
    val earlyLeaveAt: Instant? = null,
)
data class BadgeRequest(val enabled: Boolean)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "어드민 세션 출석 운영·마감")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceController(private val service: AdminAttendanceService) {
    @GetMapping
    @Operation(summary = "세션 출석 현황 조회", description = "새 운영진 정정의 selectedStatuses는 최종 저장 선택, effectiveStatus는 점수 적용 상태, correctedAt은 계산에 쓰인 정정 시각이다. status는 기존 형식과 호환되며 scoreDelta는 마감 전 예상 감점, 마감 후 확정 감점이다.")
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

    @Operation(summary = "회원 출결 상태 정정", description = "선택 상태를 전체 교체한다. 지각·조퇴만 동시 선택할 수 있다. DB 정정 시각으로 각 구간을 계산하고 1분 미만은 해당 사건 0점, 하나라도 3시간을 초과하면 결석만 반영한다. 유효한 동종 사전 보고가 정정 시각보다 먼저면 일반 감점이다. 결석 보고는 세션 시작 48시간 전까지 인정한다. 마감 이후에는 모든 상태 정정을 거절한다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "출결 정정 성공. 응답 본문 없음."),
        ApiResponse(responseCode = "409", description = "ATTENDANCE_CORRECTION_CLOSED"),
    )
    @PatchMapping("/{membershipId}")
    fun override(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long, @RequestBody request: OverrideAttendanceRequest) {
        require((request.status == null) != (request.statuses == null)) { "Send exactly one of statuses or status." }
        val selection = request.statuses ?: listOf(requireNotNull(request.status))
        require(selection.isNotEmpty() && selection.distinct().size == selection.size) { "Select non-duplicate statuses." }
        service.overrideStatus(GenerationId(generationId), sessionId, MembershipId(membershipId), selection.map { StaffAttendanceSelection.valueOf(it.name) }.toSet(), request.reason, request.checkedInAt, request.earlyLeaveAt, StaffId(actor))
    }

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

    @ExceptionHandler(ClosedAttendanceCorrectionException::class)
    fun closed(exception: ClosedAttendanceCorrectionException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("ATTENDANCE_CORRECTION_CLOSED", exception.message))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalidPayload(): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_REQUEST", "출결 정정 요청이 올바르지 않습니다."))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ATTENDANCE_REQUEST", exception.message))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun persistence(exception: AttendancePersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}
