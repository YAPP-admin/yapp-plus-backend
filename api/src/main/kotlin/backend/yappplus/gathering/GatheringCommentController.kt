package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.CreateGatheringComment
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringCommentAnchor
import backend.yappplus.gathering.application.GatheringCommentCreateClosedException
import backend.yappplus.gathering.application.GatheringCommentItem
import backend.yappplus.gathering.application.GatheringCommentQuery
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import com.fasterxml.jackson.annotation.JsonInclude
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
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class GatheringCommentPageResponse(
    @field:Schema(description = "최초 작성 시각·댓글 ID 내림차순, 최대 20건", requiredMode = Schema.RequiredMode.REQUIRED)
    val items: List<GatheringCommentResponse>,
    @field:Schema(description = "다음 페이지 커서. 마지막 페이지 또는 빈 목록은 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val nextCursor: String?,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class GatheringCommentResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val id: Long,
    @field:Schema(description = "탈퇴 작성자는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorId: Long?,
    @field:Schema(description = "작성자 표시 이름. 탈퇴 작성자는 '탈퇴 사용자'", requiredMode = Schema.RequiredMode.REQUIRED)
    val authorName: String,
    @field:Schema(description = "null이면 앱 기본 프로필 이미지 사용", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorProfileImageUrl: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val body: String,
    @field:Schema(description = "최초 작성 시각(UTC)", type = "string", format = "date-time", requiredMode = Schema.RequiredMode.REQUIRED)
    val createdAt: Instant,
    @field:Schema(description = "댓글을 한 번 이상 수정했으면 true")
    val edited: Boolean,
    @field:Schema(description = "마지막 수정 시각(UTC). 미수정 댓글은 null", type = "string", format = "date-time",
        nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val editedAt: Instant?,
    @field:Schema(description = "활동 중인 소모임에서 본인 댓글을 수정할 수 있으면 true", requiredMode = Schema.RequiredMode.REQUIRED)
    val canEdit: Boolean,
    @field:Schema(description = "활동 중인 소모임에서 본인 댓글을 삭제할 수 있으면 true", requiredMode = Schema.RequiredMode.REQUIRED)
    val canDelete: Boolean,
)

@RestController
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringCommentController(
    private val query: GatheringCommentQuery,
    private val clock: Clock,
    private val createComment: CreateGatheringComment,
) {
    @GetMapping("/api/gatherings/{gatheringId}/posts/{postId}/comments")
    @Operation(
        summary = "소모임 활동 인증 글의 댓글 목록 조회",
        description = "COM-03·MEM-04·MEM-05. 승인·미탈퇴 사용자는 소모임 소속 여부와 관계없이 열람할 수 있다. " +
            "삭제된 댓글은 제외하고 종료된 소모임은 읽기 전용이다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = GatheringCommentPageResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun read(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "활동 인증 글 ID", schema = Schema(minimum = "1"))
        @PathVariable postId: Long,
        @Parameter(description = "같은 글에 대한 이전 응답의 nextCursor", schema = Schema(minLength = 1, maxLength = 512))
        @RequestParam(required = false) cursor: String?,
    ): GatheringCommentPageResponse {
        if (gatheringId <= 0 || postId <= 0) throw InvalidCommentRequestException()
        val scope = "gathering-comments-v1|$gatheringId|$postId|"
        val page = query.read(UserId(userId), gatheringId, postId, clock.instant(), cursor?.let { decodeCursor(it, scope) })
        return GatheringCommentPageResponse(
            items = page.items.map { it.toResponse() },
            nextCursor = page.nextAnchor?.let {
                Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("$scope${it.createdAt}|${it.id}".toByteArray(Charsets.UTF_8))
            },
        )
    }

    @PostMapping(
        "/api/gatherings/{gatheringId}/posts/{postId}/comments",
        consumes = [MediaType.APPLICATION_JSON_VALUE],
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
        summary = "소모임 활동 인증 글에 댓글 작성",
        description = "COM-03·MEM-05. 승인·미탈퇴 사용자는 소모임 소속 여부와 관계없이 활동 중인 소모임의 열람 가능한 글에 댓글을 쓸 수 있다. " +
            "같은 작성자가 같은 본문으로 여러 댓글을 쓸 수 있다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "201", description = "작성 성공", content = [Content(schema = Schema(implementation = GatheringCommentCreateResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_COMMENT_CREATE_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "415", description = "application/json 이외의 요청 Content-Type", content = [Content()]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun create(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "활동 인증 글 ID", schema = Schema(minimum = "1"))
        @PathVariable postId: Long,
        @RequestBody request: GatheringCommentCreateRequest,
    ): GatheringCommentCreateResponse {
        if (gatheringId <= 0 || postId <= 0) throw InvalidCommentRequestException()
        val result = createComment.create(UserId(userId), gatheringId, postId, request.body)
        return GatheringCommentCreateResponse(
            GatheringCommentItem(result.comment, canEdit = true, canDelete = true).toResponse(), result.commentCount,
        )
    }

    @ExceptionHandler(InvalidCommentRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering ID, post ID or cursor.")

    @ExceptionHandler(InvalidGatheringCommentBodyException::class, HttpMessageNotReadableException::class)
    fun invalidBody() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, InvalidGatheringCommentBodyException().message)

    @ExceptionHandler(GatheringCommentCreateClosedException::class)
    fun closed(exception: GatheringCommentCreateClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_COMMENT_CREATE_CLOSED, exception.message)

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringActivityPostNotFoundException::class)
    fun notFound(exception: GatheringActivityPostNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_POST_NOT_FOUND, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))

    private fun decodeCursor(raw: String, scope: String): GatheringCommentAnchor = try {
        require(raw.length in 1..512)
        val decoded = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        require(decoded.startsWith(scope))
        val parts = decoded.removePrefix(scope).split('|', limit = 3)
        require(parts.size == 2)
        val createdAt = Instant.parse(parts[0])
        val id = parts[1].toLong()
        require(createdAt.atOffset(ZoneOffset.UTC).year in 1..9999 && createdAt.nano % 1_000 == 0 && id > 0)
        GatheringCommentAnchor(createdAt, id)
    } catch (_: IllegalArgumentException) {
        throw InvalidCommentRequestException()
    } catch (_: DateTimeException) {
        throw InvalidCommentRequestException()
    }
}

private class InvalidCommentRequestException : RuntimeException()

@JsonDeserialize(using = GatheringCommentCreateRequestDeserializer::class)
internal data class GatheringCommentCreateRequest(
    @field:Schema(
        description = "비어 있지 않은 일반 텍스트. 화면에 보이는 글자 기준 최대 ${GatheringCommentBody.MAX_LENGTH}자",
        type = "string",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val body: String,
)

internal class GatheringCommentCreateRequestDeserializer : ValueDeserializer<GatheringCommentCreateRequest>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext) =
        GatheringCommentCreateRequest(readGatheringCommentBody(parser, context))
}

internal data class GatheringCommentCreateResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val comment: GatheringCommentResponse,
    @field:Schema(description = "작성 직후 글에 남아 있는 댓글 수", requiredMode = Schema.RequiredMode.REQUIRED)
    val commentCount: Long,
)

private fun GatheringCommentItem.toResponse() = GatheringCommentResponse(
    id = comment.anchor.id,
    authorId = comment.authorId.value.takeUnless { comment.authorWithdrawn },
    authorName = if (comment.authorWithdrawn) "탈퇴 사용자" else comment.authorName ?: "이름 없음",
    authorProfileImageUrl = null,
    body = comment.body,
    createdAt = comment.anchor.createdAt,
    edited = comment.editedAt != null,
    editedAt = comment.editedAt,
    canEdit = canEdit,
    canDelete = canDelete,
)
