package backend.yappplus.attendance

import backend.yappplus.attendance.application.TeamPhotoNotEligibleException
import backend.yappplus.attendance.application.TeamPhotoNotFoundException
import backend.yappplus.attendance.application.TeamPhotoStorageException
import backend.yappplus.attendance.application.TeamPhotoUnavailableException
import backend.yappplus.attendance.application.WeeklyTeamPhotoFeedService
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class WeeklyTeamPhotoFeedResponse(val sessionId: Long, val sessionTitle: String, val items: List<WeeklyTeamPhotoResponse>)

data class WeeklyTeamPhotoUploaderResponse(
    val userId: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val name: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val position: Position?,
)

data class WeeklyTeamPhotoResponse(
    val photoId: Long,
    val teamId: Long,
    val teamName: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "탈퇴한 업로더는 null")
    val uploader: WeeklyTeamPhotoUploaderResponse?,
    val uploadedAt: Instant,
    @field:Schema(description = "한국 시간 MM.dd HH:mm", example = "03.07 14:25")
    val uploadedTime: String,
    @field:Schema(minimum = "0", description = "제출 당시 팀 명단 중 운영진 정정을 반영한 출석·지각·조퇴 인원")
    val attendedCount: Int,
    @field:Schema(minimum = "0", description = "제출 당시 팀 명단 인원")
    val teamMemberCount: Int,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "6개월 보관 만료 또는 객체 삭제 시 null")
    val imageUrl: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "최대 5분. URL이 없으면 null")
    val imageUrlExpiresAt: Instant?,
)

@RestController
@SecurityRequirement(name = "userBearerAuth")
@Tag(name = "Team Attendance Photos")
internal class WeeklyTeamPhotoFeedController(private val feed: WeeklyTeamPhotoFeedService) {
    @GetMapping("/api/sessions/{sessionId}/team-attendance-photos/feed")
    @Operation(summary = "팀 세션의 주차별 인증 사진 상세 피드 조회", description = "가입 승인된 현재 활동 기수 PLAYER·STAFF가 이미 시작한 세션을 조회한다. 운영진이 승인한 사진만 업로드 시각·사진 ID 내림차순으로 반환한다. 승인 사진이 없으면 items는 빈 배열이다. 응답은 Cache-Control: no-store.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공", headers = [Header(name = "Cache-Control", schema = Schema(example = "no-store"))], content = [Content(schema = Schema(implementation = WeeklyTeamPhotoFeedResponse::class))]),
        ApiResponse(responseCode = "400", description = "TEAM_PHOTO_INVALID", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 TEAM_PHOTO_NOT_ELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "TEAM_PHOTO_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "TEAM_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 TEAM_PHOTO_STORAGE_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    fun read(
        @PathVariable sessionId: Long,
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
    ): ResponseEntity<WeeklyTeamPhotoFeedResponse> {
        val result = feed.read(sessionId, UserId(userId))
        val items = result.items.map { item ->
            val photo = item.photo
            WeeklyTeamPhotoResponse(
                photo.id, photo.teamId, photo.teamName,
                photo.uploader?.let { WeeklyTeamPhotoUploaderResponse(it.userId, it.name, it.position) },
                photo.uploadedAt, UPLOADED_TIME.format(photo.uploadedAt), photo.attendedCount,
                photo.teamMemberCount, item.imageUrl, item.imageUrlExpiresAt,
            )
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(WeeklyTeamPhotoFeedResponse(sessionId, result.sessionTitle, items))
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun invalid() = failure(HttpStatus.BAD_REQUEST, "TEAM_PHOTO_INVALID")

    @ExceptionHandler(TeamPhotoNotEligibleException::class)
    fun forbidden() = failure(HttpStatus.FORBIDDEN, "TEAM_PHOTO_NOT_ELIGIBLE")

    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing() = failure(HttpStatus.NOT_FOUND, "TEAM_PHOTO_NOT_FOUND")

    @ExceptionHandler(TeamPhotoUnavailableException::class)
    fun unavailable() = failure(HttpStatus.CONFLICT, "TEAM_PHOTO_UNAVAILABLE")

    @ExceptionHandler(TeamPhotoStorageException::class)
    fun storage() = failure(HttpStatus.SERVICE_UNAVAILABLE, "TEAM_PHOTO_STORAGE_FAILED")

    private fun failure(status: HttpStatus, code: String) = ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore()).body(ErrorResponse(code, "Team photo query is unavailable."))

    private companion object {
        val UPLOADED_TIME: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MM.dd HH:mm", Locale.ROOT).withZone(ZoneId.of("Asia/Seoul"))
    }
}
