package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringParticipantRole
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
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
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

internal data class GatheringParticipantsResponse(
    val id: Long,
    val title: String,
    val subtitle: String,
    @field:Schema(
        description = GATHERING_THUMBNAIL_DESCRIPTION,
        example = GATHERING_THUMBNAIL_EXAMPLE,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val thumbnailReference: String,
    @field:Schema(description = "목록에 표시되는 현재 인원")
    val participantCount: Int,
    @field:Schema(description = "모임장을 포함한 정원")
    val capacity: Int?,
    val participants: List<GatheringParticipantResponse>,
    val openChatUrl: String?,
)

internal data class GatheringParticipantResponse(
    val name: String,
    val role: GatheringParticipantRole,
    @field:Schema(description = "최신 유효 기수 번호", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val generationNumber: Int?,
    @field:Schema(description = "같은 기수 소속의 직군", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val position: Position?,
)

@RestController
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringParticipantsController(
    private val queries: GatheringQueries,
    private val thumbnails: GatheringThumbnailUrls,
) {
    @GetMapping("/api/gatherings/{gatheringId}/participants")
    @Operation(
        summary = "앱 소모임 참여자 조회",
        description = "승인·미탈퇴 사용자가 참여자 전원을 조회한다. 모임장 우선, 합류 시각과 사용자 ID 오름차순이다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = GatheringParticipantsResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST"),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED"),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND"),
        ApiResponse(responseCode = "503", description = "MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 GATHERING_UNAVAILABLE"),
    )
    fun participants(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
    ): GatheringParticipantsResponse {
        if (gatheringId <= 0) throw InvalidGatheringIdException()
        val result = queries.appParticipants(UserId(userId), gatheringId)
        return GatheringParticipantsResponse(
            gatheringId, result.title, result.subtitle, thumbnails.resolve(result.thumbnailReference),
            result.participants.size, result.capacity,
            result.participants.map { GatheringParticipantResponse(it.name, it.role, it.generationNumber, it.position) },
            result.openChatUrl,
        )
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class, InvalidGatheringIdException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering ID.")

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound(exception: GatheringNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, exception.message)

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidGatheringIdException : RuntimeException()
