package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.DeleteGatheringComment
import backend.yappplus.gathering.application.GatheringCommentDeleteClosedException
import backend.yappplus.gathering.application.GatheringCommentDeleteForbiddenException
import backend.yappplus.gathering.application.GatheringCommentDeleteTargetNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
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
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestController
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringCommentDeleteController(private val deleteComment: DeleteGatheringComment) {
    @DeleteMapping("/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
        summary = "소모임 활동 인증 글의 본인 댓글 삭제",
        description = "COM-03·MEM-05. 활동 중이거나 종료된 소모임에서 승인·미탈퇴한 작성자가 본인 댓글을 삭제한다. " +
            "같은 권한과 상태에서 이미 삭제한 댓글을 다시 요청해도 204를 반환한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "댓글 삭제 완료", content = [Content()]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 GATHERING_COMMENT_AUTHOR_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_COMMENT_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_COMMENT_DELETE_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun delete(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(description = "활동 인증 글 ID", schema = Schema(minimum = "1")) @PathVariable postId: Long,
        @Parameter(description = "댓글 ID", schema = Schema(minimum = "1")) @PathVariable commentId: Long,
    ) {
        if (gatheringId <= 0 || postId <= 0 || commentId <= 0) throw InvalidGatheringCommentDeleteRequestException()
        deleteComment.delete(UserId(userId), gatheringId, postId, commentId)
    }

    @ExceptionHandler(InvalidGatheringCommentDeleteRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering, post or comment ID.")

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringCommentDeleteForbiddenException::class)
    fun authorRequired(exception: GatheringCommentDeleteForbiddenException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.GATHERING_COMMENT_AUTHOR_REQUIRED, exception.message)

    @ExceptionHandler(GatheringCommentDeleteTargetNotFoundException::class)
    fun notFound(exception: GatheringCommentDeleteTargetNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_COMMENT_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringCommentDeleteClosedException::class)
    fun closed(exception: GatheringCommentDeleteClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_COMMENT_DELETE_CLOSED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidGatheringCommentDeleteRequestException : RuntimeException()
