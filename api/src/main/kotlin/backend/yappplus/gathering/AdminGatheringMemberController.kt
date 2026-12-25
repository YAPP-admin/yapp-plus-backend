package backend.yappplus.gathering

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringParticipantRole
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

internal data class AdminGatheringMembersResponse(val gatheringId: Long, val members: List<AdminGatheringMemberResponse>)

internal data class AdminGatheringMemberResponse(
    val userId: Long,
    val name: String,
    val role: GatheringParticipantRole,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val generationId: Long?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val generationNumber: Int?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val membershipStatus: MembershipStatus?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val position: Position?,
)

@RestController
@Tag(name = "Admin Gathering")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminGatheringMemberController(private val queries: GatheringQueries) {
    @Operation(
        summary = "어드민 소모임 멤버 목록 조회",
        description = "모임장 우선, 가입 시각·사용자 ID 오름차순으로 조회한다. 탈퇴·제적 회원은 제외하며 최신 유효 기수의 소속 정보를 제공한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = AdminGatheringMembersResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    @GetMapping("/api/admin/gatherings/{gatheringId}/members")
    fun members(@PathVariable gatheringId: Long): AdminGatheringMembersResponse {
        require(gatheringId > 0)
        val roster = queries.adminParticipants(gatheringId)
        return AdminGatheringMembersResponse(gatheringId, roster.participants.map {
            AdminGatheringMemberResponse(
                it.userId, it.name, it.role, it.generationId, it.generationNumber, it.membershipStatus, it.position,
            )
        })
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class, IllegalArgumentException::class)
    fun invalidRequest() = ResponseEntity.badRequest().body(
        ErrorResponse(ApiErrorCode.INVALID_GATHERING_REQUEST.name, "Invalid gathering ID."),
    )

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound(exception: GatheringNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse(ApiErrorCode.GATHERING_NOT_FOUND.name, exception.message))

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse(ApiErrorCode.GATHERING_UNAVAILABLE.name, exception.message))
}
