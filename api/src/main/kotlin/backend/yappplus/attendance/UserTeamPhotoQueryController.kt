package backend.yappplus.attendance

import backend.yappplus.attendance.application.*
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class UserTeamPhotoResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "최신 제출 사진. 미제출이면 null")
    val photo: UserTeamPhotoDetailResponse?,
)
data class UserTeamPhotoUploaderResponse(val userId: Long, @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val name: String?)
data class UserTeamPhotoDetailResponse(
    val photoId: Long,
    val teamId: Long,
    val teamName: String,
    val status: UserTeamPhotoStatus,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
        description = "반려 상태의 운영진 사유. PENDING·APPROVED 또는 사유 없는 기존 REJECTED 사진은 null")
    val rejectionReason: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "최대 5분 버전 고정 URL. 6개월 보관 만료/객체 삭제 시 null")
    val imageUrl: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val imageUrlExpiresAt: Instant?,
    val uploadedAt: Instant,
    @field:Schema(description = "실제 S3 업로드 시각, 한국 시간 HH:mm", example = "14:05", pattern = "^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")
    val uploadedTime: String,
    val submittedAt: Instant,
    val uploader: UserTeamPhotoUploaderResponse,
    @field:Schema(minimum = "0", description = "제출 당시 참석자로 선택한 인원 수")
    val selectedMemberCount: Int,
    @field:Schema(description = "본인이 사진의 참석자로 선택됐는지 여부", requiredMode = Schema.RequiredMode.REQUIRED)
    val selectedMe: Boolean,
)

@RestController
@RequestMapping("/api/sessions/{sessionId}/team-attendance-photos")
@SecurityRequirement(name = "userBearerAuth")
@Tag(name = "Team Attendance Photos")
internal class UserTeamPhotoQueryController(private val service: UserTeamPhotoQueryService) {
    @GetMapping
    @Operation(summary = "본인 팀의 최신 출석 사진과 제출 정보 조회", description = "해당 세션 기수의 현재 PLAYER이며 제출 당시 팀원 명단에 포함된 사용자만 조회한다. 미선택자도 허용하고 팀 이동 후에도 스냅샷 권한을 유지한다. 팀별 최신 사진 선정 후 권한을 검사하며 REPLACED는 제외한다. PENDING·APPROVED·REJECTED 모두 조회 가능하다. rejectionReason은 REJECTED의 저장된 사유만 제공하고 나머지 상태와 사유 없는 기존 거절 사진에는 null이다. 업로드 URL 예약/S3 PUT만 완료한 미제출은 photo:null. URL은 최대 5분이며 업로드 6개월 또는 객체 삭제 후에는 URL만 null이다. 응답은 Cache-Control: no-store.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공. 사진 미제출이면 photo:null", content = [Content(schema = Schema(implementation = UserTeamPhotoResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "TEAM_PHOTO_NOT_ELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "TEAM_PHOTO_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "TEAM_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "TEAM_PHOTO_STORAGE_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    fun find(@PathVariable sessionId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): ResponseEntity<UserTeamPhotoResponse> {
        val photo = service.find(sessionId, UserId(userId))
        val detail = photo?.let { view -> view.record.let { record ->
            UserTeamPhotoDetailResponse(record.photoId, record.teamId, record.teamName, record.status, record.rejectionReason, view.imageUrl,
                view.imageUrlExpiresAt, record.uploadedAt, record.uploadedAt.atZone(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("HH:mm")),
                record.submittedAt, UserTeamPhotoUploaderResponse(record.uploaderUserId, record.uploaderName), record.selectedMemberCount, record.selectedMe)
        } }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(UserTeamPhotoResponse(detail))
    }
    @ExceptionHandler(TeamPhotoNotEligibleException::class)
    fun forbidden(e: TeamPhotoNotEligibleException) = failure(HttpStatus.FORBIDDEN, "TEAM_PHOTO_NOT_ELIGIBLE")
    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing(e: TeamPhotoNotFoundException) = failure(HttpStatus.NOT_FOUND, "TEAM_PHOTO_NOT_FOUND")
    @ExceptionHandler(TeamPhotoUnavailableException::class)
    fun unavailable(e: TeamPhotoUnavailableException) = failure(HttpStatus.CONFLICT, "TEAM_PHOTO_UNAVAILABLE")
    @ExceptionHandler(TeamPhotoStorageException::class)
    fun storage(e: TeamPhotoStorageException) = failure(HttpStatus.SERVICE_UNAVAILABLE, "TEAM_PHOTO_STORAGE_FAILED")
    private fun failure(status: HttpStatus, code: String) = ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ErrorResponse(code, "Team photo query is unavailable."))
}
