package backend.yappplus.user

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.application.FindUserProfileUseCase
import backend.yappplus.user.application.UserProfileGenerationConflictException
import backend.yappplus.user.application.UserProfileNotFoundException
import backend.yappplus.user.application.UserProfileUnavailableException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController

data class UserProfileTeamResponse(val teamId: Long, val teamName: String)

data class UserProfileResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val userId: Long,
    val name: String,
    @field:Schema(description = "선택된 기수의 회원 상태. 유효 소속이 없으면 null", nullable = true,
        allowableValues = ["PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF"])
    val membershipStatus: MembershipStatus?,
    @field:Schema(description = "선택된 기수의 DB ID. 유효 소속이 없으면 null", nullable = true)
    val generationId: Long?,
    @field:Schema(description = "선택된 기수의 표시 번호. 유효 소속이 없으면 null", nullable = true)
    val generationNumber: Int?,
    @field:Schema(description = "선택된 기수의 직군. 기록이 없거나 유효 소속이 없으면 null", nullable = true,
        allowableValues = ["PM", "DESIGN", "WEB", "MOBILE", "ANDROID", "IOS", "SERVER", "AI_NATIVE"])
    val position: Position?,
    @field:Schema(description = "선택된 기수의 팀. 팀 소속이 없으면 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val team: UserProfileTeamResponse?,
)

@RestController
@Tag(name = "User Profile", description = "사용자 본인 프로필")
@SecurityRequirement(name = "userBearerAuth")
internal class UserProfileController(private val findUserProfile: FindUserProfileUseCase) {
    @GetMapping("/api/users/me")
    @Operation(summary = "본인 프로필 조회", description = "현재 활동 기수 소속을 우선하고, 없으면 가장 높은 번호의 유효 기수 소속을 보여준다. 소속이 없으면 사용자 ID와 이름 외 필드는 null이다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = UserProfileResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "ACTIVE_GENERATION_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "USER_PROFILE_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ])
    fun find(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): UserProfileResponse =
        findUserProfile.find(UserId(userId)).let { result ->
            UserProfileResponse(result.userId, result.name, result.membershipStatus,
                result.generationId, result.generationNumber, result.position,
                result.team?.let { UserProfileTeamResponse(it.id, it.name) })
        }

    @ExceptionHandler(UserProfileNotFoundException::class)
    fun notFound(error: UserProfileNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_FAILED", error.message))

    @ExceptionHandler(UserProfileGenerationConflictException::class)
    fun conflict(error: UserProfileGenerationConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("ACTIVE_GENERATION_CONFLICT", error.message))

    @ExceptionHandler(UserProfileUnavailableException::class)
    fun unavailable(error: UserProfileUnavailableException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("USER_PROFILE_UNAVAILABLE", error.message))
}
