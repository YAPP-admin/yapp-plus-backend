package backend.yappplus.team

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.RequiresGenerationAuthority
import backend.yappplus.member.STAFF_USER_ID_ATTRIBUTE
import backend.yappplus.team.application.CreateTeamCommand
import backend.yappplus.team.application.CurrentTeamView
import backend.yappplus.team.application.GenerationNotFoundForTeamException
import backend.yappplus.team.application.ReplaceTeamMembersCommand
import backend.yappplus.team.application.TeamAssignmentStaleException
import backend.yappplus.team.application.TeamManagementService
import backend.yappplus.team.application.TeamMemberCandidateView
import backend.yappplus.team.application.TeamMemberCommand
import backend.yappplus.team.application.TeamMemberIneligibleException
import backend.yappplus.team.application.TeamMemberNotFoundException
import backend.yappplus.team.application.TeamMemberView
import backend.yappplus.team.application.TeamNameConflictException
import backend.yappplus.team.application.TeamNotFoundException
import backend.yappplus.team.application.TeamVersionConflictException
import backend.yappplus.team.application.TeamView
import backend.yappplus.team.application.UpdateTeamCommand
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class TeamMemberRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "101")
    val membershipId: Long,
    @field:Schema(description = "후보 조회 시 확인한 현재 Team ID. 미배정이면 null")
    val expectedCurrentTeamId: Long? = null,
)

data class CreateTeamRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "아끼모")
    val name: String,
    val serviceName: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val members: List<TeamMemberRequest>,
)

data class UpdateTeamRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "3")
    val expectedVersion: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "변경된 팀명")
    val name: String,
    val serviceName: String? = null,
)

data class ReplaceTeamMembersRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "3")
    val expectedVersion: Long,
    val members: List<TeamMemberRequest>,
)

data class TeamResponse(
    val teamId: Long,
    val name: String,
    val serviceName: String?,
    val totalMemberCount: Int,
    val version: Long,
    val members: List<TeamMemberResponse>,
)

data class TeamMemberResponse(val membershipId: Long, val name: String, val position: Position?)

data class TeamMemberCandidateResponse(
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val assigned: Boolean,
    val currentTeam: CurrentTeamResponse?,
)

data class CurrentTeamResponse(val teamId: Long, val name: String)

@RestController
@RequestMapping("/api/admin/generations/{generationId}")
@Tag(name = "Admin Teams", description = "기수별 Team 생성·조회·수정·삭제와 팀원 관리")
@SecurityRequirement(name = "bearerAuth")
internal class TeamController(private val service: TeamManagementService) {
    @PostMapping("/teams")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "Team 생성", description = "같은 기수의 PLAYER Membership 하나 이상으로 Team을 생성한다.")
    @ApiResponses(value = [ApiResponse(responseCode = "201", description = "생성 성공"), ApiResponse(responseCode = "400", description = "요청 오류"), ApiResponse(responseCode = "409", description = "팀명 또는 팀원 상태 충돌")])
    fun create(
        @PathVariable generationId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actorUserId: Long,
        @RequestBody request: CreateTeamRequest,
    ): ResponseEntity<TeamResponse> = ResponseEntity.status(HttpStatus.CREATED).body(
        service.create(CreateTeamCommand(generationId, request.name, request.serviceName, request.members.toCommands(), actorUserId)).toResponse(),
    )

    @GetMapping("/teams")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_SENSITIVE_READ)
    @Operation(summary = "Team 목록 조회", description = "활성 Team과 팀원을 ID 오름차순으로 조회한다.")
    fun findAll(@PathVariable generationId: Long): List<TeamResponse> = service.findAll(generationId).map(TeamView::toResponse)

    @GetMapping("/teams/{teamId}")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_SENSITIVE_READ)
    @Operation(summary = "Team 상세 조회")
    fun find(@PathVariable generationId: Long, @PathVariable teamId: Long): TeamResponse = service.find(generationId, teamId).toResponse()

    @PutMapping("/teams/{teamId}")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "Team 정보 수정")
    fun update(
        @PathVariable generationId: Long,
        @PathVariable teamId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actorUserId: Long,
        @RequestBody request: UpdateTeamRequest,
    ): TeamResponse = service.update(UpdateTeamCommand(generationId, teamId, request.expectedVersion, request.name, request.serviceName, actorUserId)).toResponse()

    @DeleteMapping("/teams/{teamId}")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "Team 삭제", description = "version 없이 Team을 soft delete하고 팀원을 미배정으로 만든다.")
    @ApiResponse(responseCode = "204", description = "삭제 성공")
    fun delete(
        @PathVariable generationId: Long,
        @PathVariable teamId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actorUserId: Long,
    ): ResponseEntity<Void> {
        service.delete(generationId, teamId, actorUserId)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/team-member-candidates")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_SENSITIVE_READ)
    @Operation(summary = "Team member 후보 조회", description = "해당 기수의 PLAYER Membership을 현재 소속 여부로 필터링한다.")
    fun candidates(
        @PathVariable generationId: Long,
        @Parameter(description = "생략하면 전체, true면 소속, false면 미배정", `in` = ParameterIn.QUERY)
        @RequestParam(required = false) assigned: Boolean?,
    ): List<TeamMemberCandidateResponse> = service.findCandidates(generationId, assigned).map(TeamMemberCandidateView::toResponse)

    @PutMapping("/teams/{teamId}/members")
    @RequiresGenerationAuthority(GenerationAuthorityCode.GENERATION_WRITE)
    @Operation(summary = "Team 팀원 전체 교체", description = "선택한 팀원으로 전체 교체하며 다른 Team 소속자는 원자적으로 이동한다.")
    fun replaceMembers(
        @PathVariable generationId: Long,
        @PathVariable teamId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) actorUserId: Long,
        @RequestBody request: ReplaceTeamMembersRequest,
    ): TeamResponse = service.replaceMembers(ReplaceTeamMembersCommand(generationId, teamId, request.expectedVersion, request.members.toCommands(), actorUserId)).toResponse()

    @ExceptionHandler(GenerationNotFoundForTeamException::class)
    fun generationNotFound(exception: GenerationNotFoundForTeamException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(TeamMemberNotFoundException::class)
    fun memberNotFound(exception: TeamMemberNotFoundException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("TEAM_MEMBER_NOT_FOUND", exception.message))

    @ExceptionHandler(TeamNotFoundException::class)
    fun notFound(exception: TeamNotFoundException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("TEAM_NOT_FOUND", exception.message))

    @ExceptionHandler(TeamNameConflictException::class, TeamMemberIneligibleException::class, TeamVersionConflictException::class, TeamAssignmentStaleException::class)
    fun conflict(exception: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse(exception.errorCode(), exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> = ResponseEntity.badRequest().body(ErrorResponse("INVALID_TEAM_REQUEST", exception.message))
}

private fun List<TeamMemberRequest>.toCommands() = map { TeamMemberCommand(it.membershipId, it.expectedCurrentTeamId) }

private fun TeamView.toResponse() = TeamResponse(teamId, name, serviceName, totalMemberCount, version, members.map { TeamMemberResponse(it.membershipId, it.name, it.position) })
private fun TeamMemberCandidateView.toResponse() = TeamMemberCandidateResponse(membershipId, name, position, assigned, currentTeam?.let { CurrentTeamResponse(it.teamId, it.name) })
private fun RuntimeException.errorCode() = when (this) {
    is TeamNameConflictException -> "TEAM_NAME_CONFLICT"
    is TeamMemberIneligibleException -> "TEAM_MEMBER_INELIGIBLE"
    is TeamVersionConflictException -> "TEAM_VERSION_CONFLICT"
    is TeamAssignmentStaleException -> "TEAM_ASSIGNMENT_STALE"
    else -> "TEAM_CONFLICT"
}
