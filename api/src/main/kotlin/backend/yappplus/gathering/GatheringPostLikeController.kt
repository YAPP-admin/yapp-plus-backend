package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostLikes
import backend.yappplus.gathering.application.GatheringPostLikesClosedException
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
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

internal data class GatheringPostLikeResponse(
    @field:Schema(description = "호출자의 좋아요 여부", requiredMode = Schema.RequiredMode.REQUIRED)
    val likedByMe: Boolean,
    @field:Schema(description = "변경 직후 해당 글의 전체 좋아요 수", minimum = "0", requiredMode = Schema.RequiredMode.REQUIRED)
    val likeCount: Long,
)

@RestController
@RequestMapping("/api/gatherings/{gatheringId}/posts/{postId}/likes/me")
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
@ApiResponses(
    ApiResponse(responseCode = "200", description = "현재 좋아요 상태", content = [Content(schema = Schema(implementation = GatheringPostLikeResponse::class))]),
    ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND (열람 가능한 모임 또는 해당 모임의 글이 없음)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "409", description = "GATHERING_POST_LIKES_CLOSED (활동 시작 전 또는 반려 상태)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
)
internal class GatheringPostLikeController(private val likes: GatheringPostLikes) {
    @PutMapping
    @Operation(summary = "소모임 인증 글 좋아요", description = "COM-03·MEM-05. 활동 중이거나 종료된 소모임에서 승인·미탈퇴 사용자의 좋아요를 추가한다. 이미 추가된 상태에서도 현재 집계를 반환한다.")
    fun like(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(description = "인증 글 ID", schema = Schema(minimum = "1")) @PathVariable postId: Long,
    ): GatheringPostLikeResponse = setLike(userId, gatheringId, postId, liked = true)

    @DeleteMapping
    @Operation(summary = "소모임 인증 글 좋아요 취소", description = "COM-03·MEM-05. 활동 중이거나 종료된 소모임에서 본인 좋아요를 취소한다. 이미 취소된 상태에서도 현재 집계를 반환한다.")
    fun unlike(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(description = "인증 글 ID", schema = Schema(minimum = "1")) @PathVariable postId: Long,
    ): GatheringPostLikeResponse = setLike(userId, gatheringId, postId, liked = false)

    private fun setLike(userId: Long, gatheringId: Long, postId: Long, liked: Boolean): GatheringPostLikeResponse {
        if (gatheringId <= 0 || postId <= 0) throw InvalidGatheringLikeRequestException()
        val state = likes.setLike(UserId(userId), gatheringId, postId, liked)
        return GatheringPostLikeResponse(state.likedByMe, state.likeCount)
    }

    @ExceptionHandler(InvalidGatheringLikeRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering or post ID.")

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound() = error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, "Gathering or activity post not found.")

    @ExceptionHandler(GatheringPostLikesClosedException::class)
    fun likesClosed(exception: GatheringPostLikesClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_POST_LIKES_CLOSED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidGatheringLikeRequestException : RuntimeException()
