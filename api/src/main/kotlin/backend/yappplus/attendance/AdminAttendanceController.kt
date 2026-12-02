package backend.yappplus.attendance

import backend.yappplus.attendance.application.ClosedAttendanceCorrectionException
import backend.yappplus.attendance.application.TeamAttendanceCloseBlockedException
import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AdminAttendanceService
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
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
data class OverrideAttendanceRequest(
    @field:Schema(description = "전체 운영진 선택. 빈 배열은 자동 판정으로 복원한다. 소급 등록에는 빈 배열을 사용할 수 없다. 지각 하나와 조퇴 하나만 함께 선택할 수 있다.", requiredMode = Schema.RequiredMode.REQUIRED)
    val statuses: List<StaffAttendanceSelection>,
    val reason: String? = null,
)
data class BadgeRequest(val enabled: Boolean)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/attendance")
@Tag(name = "Admin Attendance", description = "어드민 세션 출석 운영·마감")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminAttendanceController(private val service: AdminAttendanceService) {
    @GetMapping
    @Operation(summary = "세션 출석 현황 조회", description = "새 운영진 정정의 selectedStatuses는 최종 저장 선택, effectiveStatus는 점수 적용 상태, correctedAt은 운영진 정정 기록 시각이다. attendanceRegistered는 출결 행 존재 여부이며, status는 기존 형식과 호환된다. scoreDelta는 마감 전 예상 감점, 마감 후 확정 감점이다.")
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

    @Operation(summary = "회원 출결 상태 정정", description = "선택 상태를 전체 교체한다. 지각과 조퇴는 각각 한 종류까지 함께 선택할 수 있다. 사전 보고·출석 시각·정정 시각과 무관하게 선택별 지정 점수를 적용한다. 빈 배열은 자동 판정으로 복원한다. 마감 후에는 확정 출결을 정정하거나 마감 뒤 가입한 현재 PLAYER의 미등록 출결 또는 확정 점수가 없는 미정 출결을 선택 상태로 소급 확정한다. 마감 시각을 유지한 채 해당 회원의 점수를 확정한다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "출결 정정 성공. 응답 본문 없음."),
        ApiResponse(responseCode = "409", description = "ATTENDANCE_CORRECTION_CLOSED. 확정 출결을 정정할 수 없거나 소급 등록에 빈 선택을 보낸 경우"),
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
        content = [Content(schema = Schema(implementation = OverrideAttendanceRequest::class))])
    @PatchMapping("/{membershipId}")
    fun override(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long, @RequestBody body: JsonNode) {
        require(body.isObject && body.properties().all { (key, _) -> key == "statuses" || key == "reason" }) {
            "Only statuses and reason are allowed."
        }
        val statuses = body["statuses"]
        require(statuses != null && statuses.isArray && statuses.size() <= 2) { "statuses must be an array of up to two values." }
        val selection = (0 until statuses.size()).map { index ->
            val value = requireNotNull(statuses[index])
            require(value.isString) { "Attendance status must be a string." }
            StaffAttendanceSelection.valueOf(value.stringValue())
        }
        require(selection.distinct().size == selection.size) { "Statuses must not be repeated." }
        val reason = body["reason"]?.let {
            require(it.isNull || it.isString) { "reason must be a string." }
            if (it.isNull) null else it.stringValue()
        }
        service.overrideStatus(GenerationId(generationId), sessionId, MembershipId(membershipId), selection.toSet(), reason, StaffId(actor))
    }

    @PatchMapping("/{membershipId}/badge")
    fun badge(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable membershipId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long, @RequestBody request: BadgeRequest) =
        service.toggleBadge(GenerationId(generationId), sessionId, MembershipId(membershipId), request.enabled, StaffId(actor))

    @Operation(summary = "세션 출석 마감", description = "TEAM은 세션 종료 이후 PENDING 사진이 없을 때만 마감한다. 종료 전은 TEAM_ATTENDANCE_CLOSE_TOO_EARLY, 사진 심사 대기는 TEAM_ATTENDANCE_PENDING으로 거절한다.")
    @PostMapping("/close")
    fun close(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long) = service.close(GenerationId(generationId), sessionId, StaffId(actor))

    @PostMapping("/close/cancel")
    fun cancel(@PathVariable generationId: Long, @PathVariable sessionId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) actor: Long) = service.cancelClose(GenerationId(generationId), sessionId, StaffId(actor))

    @ExceptionHandler(AttendanceSessionNotFoundException::class)
    fun sessionNotFound(exception: AttendanceSessionNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(TeamAttendanceCloseBlockedException::class)
    fun teamCloseBlocked(exception: TeamAttendanceCloseBlockedException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse(
            if (exception.beforeEnd) "TEAM_ATTENDANCE_CLOSE_TOO_EARLY" else "TEAM_ATTENDANCE_PENDING", exception.message,
        ))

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
