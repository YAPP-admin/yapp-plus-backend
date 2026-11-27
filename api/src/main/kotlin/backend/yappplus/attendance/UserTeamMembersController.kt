package backend.yappplus.attendance

import backend.yappplus.attendance.application.*
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import com.fasterxml.jackson.annotation.JsonProperty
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

data class UserTeamMembersResponse(val teamId: Long, val teamName: String, val members: List<UserTeamMemberResponse>)
data class UserTeamMemberResponse(
    val membershipId: Long,
    val name: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "현재 기수 직군. 미지정이면 null")
    val position: Position?,
    @get:JsonProperty("isMe")
    @get:Schema(name = "isMe", requiredMode = Schema.RequiredMode.REQUIRED, description = "로그인한 본인이면 true")
    val isMe: Boolean,
)

@RestController
@RequestMapping("/api/sessions/{sessionId}/team-members")
@SecurityRequirement(name = "userBearerAuth")
@Tag(name = "Team Attendance Photos")
internal class UserTeamMembersController(private val service: UserTeamMembersQueryService) {
    @GetMapping
    @Operation(summary = "팀 사진 참석자 선택용 본인 팀원 조회", description = "대상 TEAM 세션 기수의 현재 PLAYER이며 삭제되지 않은 팀에 소속된 사용자만 조회한다. 현재 같은 팀의 활성 PLAYER를 membershipId 오름차순으로 반환한다. 본인만 isMe=true이며 직군 미지정은 null이다. 다른 역할과 탈퇴·soft delete 사용자는 선택 대상에서 제외한다. 사진 제출 시간 제한은 이 조회에 적용하지 않는다. 최종 사진 제출에서 현재 팀·선택 명단을 다시 검증한다. Cache-Control: no-store.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "현재 본인 팀의 참석 선택 가능 명단", content = [Content(schema = Schema(implementation = UserTeamMembersResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "TEAM_PHOTO_NOT_ELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "TEAM_PHOTO_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "TEAM_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "TEAM_PHOTO_STORAGE_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    fun find(@PathVariable sessionId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): ResponseEntity<UserTeamMembersResponse> {
        val team = service.find(sessionId, UserId(userId))
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(UserTeamMembersResponse(team.teamId, team.teamName,
            team.members.map { UserTeamMemberResponse(it.membershipId, it.name, it.position, it.userId == userId) }))
    }
    @ExceptionHandler(TeamPhotoNotEligibleException::class)
    fun forbidden(e: TeamPhotoNotEligibleException) = failure(HttpStatus.FORBIDDEN, "TEAM_PHOTO_NOT_ELIGIBLE")
    @ExceptionHandler(TeamPhotoNotFoundException::class)
    fun missing(e: TeamPhotoNotFoundException) = failure(HttpStatus.NOT_FOUND, "TEAM_PHOTO_NOT_FOUND")
    @ExceptionHandler(TeamPhotoUnavailableException::class)
    fun unavailable(e: TeamPhotoUnavailableException) = failure(HttpStatus.CONFLICT, "TEAM_PHOTO_UNAVAILABLE")
    @ExceptionHandler(TeamPhotoStorageException::class)
    fun storage(e: TeamPhotoStorageException) = failure(HttpStatus.SERVICE_UNAVAILABLE, "TEAM_PHOTO_STORAGE_FAILED")
    private fun failure(status: HttpStatus, code: String) = ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ErrorResponse(code, "Team member query is unavailable."))
}
