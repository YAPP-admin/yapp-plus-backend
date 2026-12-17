package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.DeleteGatheringPost
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostDeleteClosedException
import backend.yappplus.gathering.application.GatheringPostDeleteForbiddenException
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
internal class GatheringPostDeleteController(private val deletion: DeleteGatheringPost) {
    @DeleteMapping("/api/gatherings/{gatheringId}/posts/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
        summary = "소모임 활동 인증 글 삭제",
        description = "COM-03·MEM-05. 활동 중인 소모임의 현재 참가자가 본인이 작성한 인증 글을 삭제한다. " +
            "그 주차의 마지막 글을 삭제하면 미인증으로 돌아간다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "삭제 성공", content = [Content()]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 GATHERING_POST_DELETE_FORBIDDEN", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND (모임 또는 해당 모임의 글이 없거나 이미 삭제됨)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_POST_DELETE_CLOSED (소모임이 활동 중이 아님)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun delete(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(description = "인증 글 ID", schema = Schema(minimum = "1")) @PathVariable postId: Long,
    ) {
        if (gatheringId <= 0 || postId <= 0) throw InvalidGatheringPostDeleteRequestException()
        deletion.delete(UserId(userId), gatheringId, postId)
    }

    @ExceptionHandler(InvalidGatheringPostDeleteRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() =
        error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering ID or post ID.")

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringPostDeleteForbiddenException::class)
    fun forbidden(exception: GatheringPostDeleteForbiddenException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.GATHERING_POST_DELETE_FORBIDDEN, exception.message)

    @ExceptionHandler(GatheringActivityPostNotFoundException::class)
    fun notFound(exception: GatheringActivityPostNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_POST_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringPostDeleteClosedException::class)
    fun closed(exception: GatheringPostDeleteClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_POST_DELETE_CLOSED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidGatheringPostDeleteRequestException : RuntimeException()
