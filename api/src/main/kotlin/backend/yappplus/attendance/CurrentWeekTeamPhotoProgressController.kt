package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.CurrentWeekTeamPhotoProgressService
import backend.yappplus.attendance.application.TeamPhotoNotFoundException
import backend.yappplus.attendance.application.TeamPhotoProgressNotEligibleException
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController

data class CurrentWeekTeamPhotoProgressResponse(
    val sessionId: Long,
    val sessionName: String,
    val approvedTeamCount: Int,
    val totalTeamCount: Int,
    val teams: List<TeamPhotoProgressResponse>,
)

data class TeamPhotoProgressResponse(
    val teamId: Long,
    val teamName: String,
    val approved: Boolean,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
        description = "승인된 사진 제출자의 해당 기수 직군. 미승인 또는 직군이 없으면 null.")
    val uploaderPosition: Position?,
)

@RestController
@SecurityRequirement(name = "userBearerAuth")
@Tag(name = "Team Attendance Photos")
internal class CurrentWeekTeamPhotoProgressController(private val service: CurrentWeekTeamPhotoProgressService) {
    @GetMapping("/api/sessions/current-week/team-attendance-photos")
    @Operation(
        summary = "이번 주 팀 세션 인증 현황 조회",
        description = "KST 일~토에 시작한 TEAM 세션 중 진행 중인 세션 우선, 없으면 가장 최근에 종료된 세션을 조회한다. " +
            "가입 승인된 해당 기수 PLAYER와 STAFF만 접근할 수 있다. 삭제되지 않은 팀을 ID 오름차순으로 반환한다.",
        responses = [ApiResponse(
            responseCode = "200", description = "팀별 인증 현황 조회 성공",
            content = [Content(mediaType = "application/json", schema = Schema(implementation = CurrentWeekTeamPhotoProgressResponse::class))],
            headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
        )],
    )
    fun find(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): ResponseEntity<CurrentWeekTeamPhotoProgressResponse> {
        val progress = service.find(UserId(userId))
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            CurrentWeekTeamPhotoProgressResponse(
                progress.sessionId, progress.sessionName, progress.teams.count { it.approved }, progress.teams.size,
                progress.teams.map { TeamPhotoProgressResponse(it.teamId, it.teamName, it.approved, it.uploaderPosition) },
            ),
        )
    }

    @ExceptionHandler(TeamPhotoProgressNotEligibleException::class)
    fun forbidden() = failure(HttpStatus.FORBIDDEN, "TEAM_PHOTO_PROGRESS_NOT_ELIGIBLE", "Session generation membership is required.")

    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing() = failure(HttpStatus.NOT_FOUND, "TEAM_PHOTO_NOT_FOUND", "No started team session this week.")

    @ExceptionHandler(ActiveGenerationConflictException::class)
    fun conflicting() = failure(HttpStatus.CONFLICT, "ACTIVE_GENERATION_CONFLICT", "More than one active generation exists.")

    @ExceptionHandler(AttendancePersistenceException::class)
    fun unavailable() = failure(HttpStatus.SERVICE_UNAVAILABLE, "ATTENDANCE_UNAVAILABLE", "Team photo progress query is unavailable.")

    private fun failure(status: HttpStatus, code: String, message: String) =
        ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ErrorResponse(code, message))
}
