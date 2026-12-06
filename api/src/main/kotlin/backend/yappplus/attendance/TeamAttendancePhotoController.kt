package backend.yappplus.attendance

import backend.yappplus.attendance.application.*
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.*

internal data class PresignTeamPhotoRequest(val filename: String, val contentType: String, val sizeBytes: Long, val checksumSha256: String)
internal data class SubmitTeamPhotoRequest(val imageKey: String, val selectedMembershipIds: Set<Long>)
internal data class DecideTeamPhotoRequest(val decision: TeamPhotoDecision, val reason: String? = null)
internal data class TeamPhotoListResponse(val items: List<TeamPhotoWithUrl>)

@RestController
@RequestMapping("/api/sessions/{sessionId}/team-attendance-photos")
@Tag(name = "Team Attendance Photos", description = "TEAM 세션 출석 사진 제출")
@SecurityRequirement(name = "userBearerAuth")
internal class TeamAttendancePhotoController(private val service: TeamAttendancePhotoService) {
    @PostMapping("/presign")
    @Operation(summary = "팀 출석 사진 업로드 URL 발급", description = "TEAM 세션 시작 정각부터 종료 직전까지 가능하다. 출석 마감이나 시간창 밖이면 409 TEAM_PHOTO_UNAVAILABLE이다. URL 발급은 출석 인증이 아니며 최종 제출 때 다시 검사한다.")
    fun presign(@PathVariable sessionId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
                @RequestBody request: PresignTeamPhotoRequest): TeamPhotoUploadUrl = service.presign(
        TeamPhotoPresignCommand(sessionId, UserId(userId), request.filename, request.contentType, request.sizeBytes, request.checksumSha256))

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "팀 출석 사진 최종 제출", description = "TEAM 세션 시작 정각부터 종료 직전까지 가능하다. 서버는 제출 트랜잭션의 필수 잠금 이후 DB 시각으로 시간창을 다시 검사하며, 종료 정각 이후나 출석 마감 후에는 409 TEAM_PHOTO_UNAVAILABLE이다.")
    fun submit(@PathVariable sessionId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
               @RequestBody request: SubmitTeamPhotoRequest): TeamPhotoSubmitted = service.submit(
        TeamPhotoSubmitCommand(sessionId, UserId(userId), request.imageKey, request.selectedMembershipIds))

    @ExceptionHandler(TeamPhotoInvalidException::class)
    fun invalid(e: TeamPhotoInvalidException) = ResponseEntity.badRequest().body(ErrorResponse("TEAM_PHOTO_INVALID", e.message))
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalidBody(e: HttpMessageNotReadableException) = ResponseEntity.badRequest().body(ErrorResponse("TEAM_PHOTO_INVALID", "Invalid team photo request."))
    @ExceptionHandler(TeamPhotoUnavailableException::class)
    fun unavailable(e: TeamPhotoUnavailableException) = ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("TEAM_PHOTO_UNAVAILABLE", e.message))
    @ExceptionHandler(TeamPhotoNotEligibleException::class)
    fun forbidden(e: TeamPhotoNotEligibleException) = ResponseEntity.status(HttpStatus.FORBIDDEN).body(ErrorResponse("TEAM_PHOTO_NOT_ELIGIBLE", e.message))
    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing(e: TeamPhotoNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("TEAM_PHOTO_NOT_FOUND", e.message))
    @ExceptionHandler(TeamPhotoStorageException::class)
    fun storage(e: TeamPhotoStorageException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("TEAM_PHOTO_STORAGE_FAILED", e.message))
}

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos")
@Tag(name = "Admin Team Attendance Photos", description = "운영진 팀 출석 사진 판단")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminTeamAttendancePhotoController(private val service: TeamAttendancePhotoService) {
    @GetMapping
    @Operation(summary = "팀 출석 사진 및 전체 팀원 보고 조회", description = "모든 Staff가 기수·세션의 전체 사진과 제출 당시 팀원·최신 종류별 보고를 조회한다. 사진은 제출 시각·ID 내림차순, 팀원은 membershipId 오름차순이다. 사진이 없으면 items는 빈 배열이며 6개월이 지난 사진의 readUrl은 null이다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "팀 사진 목록", content = [Content(schema = Schema(implementation = TeamPhotoListResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "TEAM_PHOTO_NOT_FOUND: 세션 없음 또는 기수 불일치", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE: DB 조회 실패 / TEAM_PHOTO_STORAGE_FAILED: 사진 URL 발급 실패", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun list(@PathVariable generationId: Long, @PathVariable sessionId: Long): TeamPhotoListResponse =
        TeamPhotoListResponse(service.list(GenerationId(generationId), sessionId))

    @PostMapping("/{photoId}/decision")
    @Operation(summary = "팀 출석 사진 승인 또는 거절", description = "승인된 사진의 선택 회원은 사진 제출 시각을 유지하며 지각 없이 정상 출석(0점)으로 처리한다. 운영진의 별도 출결 정정은 우선한다. 사진에 선택되고 최종 출석이 인정된 해당 기수의 승인된 PLAYER에게 앱 알림과 FCM 발송 작업을 생성한다.")
    fun decide(@PathVariable generationId: Long, @PathVariable sessionId: Long, @PathVariable photoId: Long,
               @RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long, @RequestBody request: DecideTeamPhotoRequest): TeamPhotoDecided =
        service.decide(TeamPhotoDecisionCommand(GenerationId(generationId), sessionId, photoId, request.decision, request.reason, StaffId(staffId)))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalidBody(e: HttpMessageNotReadableException) = ResponseEntity.badRequest().body(ErrorResponse("TEAM_PHOTO_INVALID", "Invalid team photo decision."))
    @ExceptionHandler(TeamPhotoInvalidException::class)
    fun invalid(e: TeamPhotoInvalidException) = ResponseEntity.badRequest().body(ErrorResponse("TEAM_PHOTO_INVALID", e.message))

    @ExceptionHandler(TeamPhotoUnavailableException::class)
    fun unavailable(e: TeamPhotoUnavailableException) = ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("TEAM_PHOTO_UNAVAILABLE", e.message))
    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing(e: TeamPhotoNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("TEAM_PHOTO_NOT_FOUND", e.message))
    @ExceptionHandler(TeamPhotoStorageException::class)
    fun storage(e: TeamPhotoStorageException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("TEAM_PHOTO_STORAGE_FAILED", e.message))
    @ExceptionHandler(backend.yappplus.attendance.application.AttendancePersistenceException::class)
    fun attendancePersistence(e: backend.yappplus.attendance.application.AttendancePersistenceException) =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("ATTENDANCE_UNAVAILABLE", e.message))
}
