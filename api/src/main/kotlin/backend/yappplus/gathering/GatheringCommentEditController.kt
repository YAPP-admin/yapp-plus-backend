package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.EditGatheringComment
import backend.yappplus.gathering.application.GatheringCommentAuthorRequiredException
import backend.yappplus.gathering.application.GatheringCommentEditClosedException
import backend.yappplus.gathering.application.GatheringCommentNotFoundException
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
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant

@JsonDeserialize(using = GatheringCommentEditRequestDeserializer::class)
internal data class GatheringCommentEditRequest(
    @field:Schema(
        description = "비어 있지 않은 댓글 본문. 화면에 보이는 글자 기준 최대 ${GatheringCommentBody.MAX_LENGTH}자",
        type = "string",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val body: String,
)

internal data class GatheringCommentEditResponse(
    val id: Long,
    val body: String,
    @field:Schema(description = "최초 작성 시각(UTC)", type = "string", format = "date-time")
    val createdAt: Instant,
    @field:Schema(description = "수정 여부. 수정 성공 시 true")
    val edited: Boolean,
    @field:Schema(description = "마지막 수정 시각(UTC)", type = "string", format = "date-time")
    val editedAt: Instant,
)

@RestController
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringCommentEditController(private val editComment: EditGatheringComment) {
    @PatchMapping(
        "/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}",
        consumes = [MediaType.APPLICATION_JSON_VALUE],
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    @Operation(
        summary = "소모임 활동 인증 글의 본인 댓글 수정",
        description = "COM-03·MEM-05. 활동 중인 소모임에서 승인·미탈퇴한 댓글 작성자가 본문을 수정한다. " +
            "최초 작성 시각과 목록 순서는 유지한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "수정 성공", content = [Content(schema = Schema(implementation = GatheringCommentEditResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 GATHERING_COMMENT_AUTHOR_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_COMMENT_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_COMMENT_EDIT_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "415", description = "application/json 이외의 요청 Content-Type", content = [Content()]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun edit(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "활동 인증 글 ID", schema = Schema(minimum = "1"))
        @PathVariable postId: Long,
        @Parameter(description = "댓글 ID", schema = Schema(minimum = "1"))
        @PathVariable commentId: Long,
        @RequestBody request: GatheringCommentEditRequest,
    ): GatheringCommentEditResponse {
        if (gatheringId <= 0 || postId <= 0 || commentId <= 0) {
            throw InvalidGatheringCommentEditRequestException()
        }
        val result = editComment.edit(UserId(userId), gatheringId, postId, commentId, request.body)
        return GatheringCommentEditResponse(result.id, result.body, result.createdAt, true, result.editedAt)
    }

    @ExceptionHandler(
        InvalidGatheringCommentEditRequestException::class,
        InvalidGatheringCommentBodyException::class,
        HttpMessageNotReadableException::class,
        MethodArgumentTypeMismatchException::class,
    )
    fun invalidRequest() = error(
        HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST,
        "Provide positive IDs and a non-blank comment of at most ${GatheringCommentBody.MAX_LENGTH} characters.",
    )

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringCommentAuthorRequiredException::class)
    fun authorRequired(exception: GatheringCommentAuthorRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.GATHERING_COMMENT_AUTHOR_REQUIRED, exception.message)

    @ExceptionHandler(GatheringCommentNotFoundException::class)
    fun notFound(exception: GatheringCommentNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_COMMENT_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringCommentEditClosedException::class)
    fun closed(exception: GatheringCommentEditClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_COMMENT_EDIT_CLOSED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidGatheringCommentEditRequestException : RuntimeException()

internal class GatheringCommentEditRequestDeserializer : ValueDeserializer<GatheringCommentEditRequest>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext) =
        GatheringCommentEditRequest(readGatheringCommentBody(parser, context))
}

internal fun readGatheringCommentBody(parser: JsonParser, context: DeserializationContext): String {
    val body = context.readTree(parser).get("body")
    if (body?.isString != true || parser.nextToken() != null) throw InvalidGatheringCommentBodyException()
    return body.stringValue()
}
