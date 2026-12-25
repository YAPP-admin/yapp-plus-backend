package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringActivityNotStartedException
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringActivityPostPreview
import backend.yappplus.gathering.application.GatheringActivityPostView
import backend.yappplus.gathering.application.GatheringActivityQuery
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostAnchor
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class GatheringActivityResponse(
    @field:Schema(description = "1주차부터 현재 또는 실제 마지막 활동 주차까지의 인증 요약", requiredMode = Schema.RequiredMode.REQUIRED)
    val weeks: List<GatheringActivityWeekResponse>,
    @field:Schema(description = "활동 중인 소모임의 모임장 또는 모임멤버이면 true", requiredMode = Schema.RequiredMode.REQUIRED)
    val canWrite: Boolean,
    @field:Schema(description = "인증 주차·작성 시각·글 ID 내림차순, 최대 20건", requiredMode = Schema.RequiredMode.REQUIRED)
    val items: List<GatheringActivityPostResponse>,
    @field:Schema(description = "다음 페이지 요청용 커서. 마지막 페이지는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val nextCursor: String?,
)

internal data class GatheringActivityWeekResponse(
    @field:Schema(minimum = "1", maximum = "14")
    val week: Int,
    @field:Schema(description = "삭제되지 않은 인증 글이 하나 이상이면 true")
    val completed: Boolean,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class GatheringActivityPostResponse(
    val id: Long,
    @field:Schema(description = "작성자가 선택한 인증 주차", minimum = "1", maximum = "14")
    val week: Int,
    @field:Schema(description = "실제 작성 시각(UTC)", type = "string", format = "date-time")
    val createdAt: Instant,
    val authorId: Long,
    @field:Schema(description = "작성자 이름. 이름이 삭제된 계정은 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorName: String?,
    @field:Schema(description = "작성자가 본문을 생략하면 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val body: String?,
    @field:Schema(description = "등록 순서대로 앞의 최대 3장에 대한 사진 참조")
    val photoPreviewReferences: List<String>,
    @field:ArraySchema(
        maxItems = 3,
        schema = Schema(
            type = "string",
            format = "uri",
            example = "https://photos.example.com/activity/1.jpg?X-Amz-Expires=300&X-Amz-Signature=example",
        ),
        arraySchema = Schema(
            description = "사진 참조와 같은 등록 순서의 5분 유효 사진 읽기 URL. 조회할 때마다 발급한다.",
            requiredMode = Schema.RequiredMode.REQUIRED,
        ),
    )
    val photoPreviewUrls: List<String>,
    @field:Schema(description = "등록한 사진 전체 개수")
    val photoCount: Int,
    val likeCount: Long,
    @field:Schema(description = "삭제되지 않은 댓글 개수")
    val commentCount: Long,
    val likedByMe: Boolean,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class GatheringActivityPostDetailResponse(
    val id: Long,
    @field:Schema(minimum = "1", maximum = "14")
    val week: Int,
    @field:Schema(type = "string", format = "date-time")
    val createdAt: Instant,
    @field:Schema(description = "탈퇴 작성자의 ID는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorId: Long?,
    @field:Schema(description = "탈퇴 작성자는 '탈퇴 사용자'", requiredMode = Schema.RequiredMode.REQUIRED)
    val authorName: String,
    @field:Schema(description = "null이면 앱에서 기본 프로필 이미지를 표시", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorProfileImageUrl: String?,
    @field:Schema(description = "본문을 생략하면 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val body: String?,
    @field:Schema(description = "등록 순서대로 제공되는 5분 유효 사진 읽기 URL")
    val photoUrls: List<String>,
    @field:Schema(description = "사진 URL과 같은 순서의 수정 요청용 참조", requiredMode = Schema.RequiredMode.REQUIRED)
    val photoReferences: List<String>,
    val likeCount: Long,
    val commentCount: Long,
    val likedByMe: Boolean,
)

@RestController
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringActivityController(private val query: GatheringActivityQuery, private val clock: Clock) {
    @GetMapping("/api/gatherings/{gatheringId}/activity")
    @Operation(
        summary = "소모임 활동 기록과 인증 글 조회",
        description = "COM-03·MEM-05. 승인·미탈퇴 사용자가 활동 중이거나 종료된 소모임을 열람한다. " +
            "주차 기준은 한국 시간이다. 주차 요약은 매 페이지 제공되며 삭제된 글·댓글은 집계에서 제외한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = GatheringActivityResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_ACTIVITY_NOT_STARTED (모집 중 또는 반려)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE, MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun read(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "같은 사용자·소모임의 이전 응답 nextCursor", schema = Schema(minLength = 1, maxLength = 512))
        @RequestParam(required = false) cursor: String?,
    ): GatheringActivityResponse {
        if (gatheringId <= 0) throw InvalidActivityRequestException()
        val scope = "gathering-activity-v1|$userId|$gatheringId|"
        val page = query.read(UserId(userId), gatheringId, clock.instant(), cursor?.let { decodeActivityCursor(it, scope) })
        return GatheringActivityResponse(
            page.weeks.map { GatheringActivityWeekResponse(it.number, it.completed) },
            page.canWrite,
            page.items.map(GatheringActivityPostPreview::toResponse),
            page.nextAnchor?.let {
                Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("$scope${it.week.number}|${it.createdAt}|${it.id}".toByteArray(Charsets.UTF_8))
            },
        )
    }

    @GetMapping("/api/gatherings/{gatheringId}/posts/{postId}")
    @Operation(
        summary = "소모임 활동 인증 글 상세 조회",
        description = "COM-03·MEM-04·MEM-05. 비멤버를 포함한 승인·미탈퇴 사용자가 활동 중이거나 종료된 소모임의 인증 글을 읽는다. 댓글 목록은 별도 요청한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = GatheringActivityPostDetailResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE, MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun readPost(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "인증 글 ID", schema = Schema(minimum = "1"))
        @PathVariable postId: Long,
    ): GatheringActivityPostDetailResponse {
        if (gatheringId <= 0 || postId <= 0) throw InvalidActivityRequestException("Invalid gathering ID or post ID.")
        return query.readPost(UserId(userId), gatheringId, postId, clock.instant()).toDetailResponse()
    }

    @ExceptionHandler(GatheringActivityPostNotFoundException::class)
    fun postNotFound(exception: GatheringActivityPostNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_POST_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringPhotoUnavailableException::class)
    fun photoUnavailable(exception: GatheringPhotoUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_PHOTO_UNAVAILABLE, exception.message)

    @ExceptionHandler(InvalidActivityRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest(exception: RuntimeException) = error(
        HttpStatus.BAD_REQUEST,
        ApiErrorCode.INVALID_GATHERING_REQUEST,
        (exception as? InvalidActivityRequestException)?.message ?: "Invalid gathering path parameter.",
    )

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound(exception: GatheringNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringActivityNotStartedException::class)
    fun notStarted(exception: GatheringActivityNotStartedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_ACTIVITY_NOT_STARTED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

internal fun GatheringActivityPostView.toDetailResponse(): GatheringActivityPostDetailResponse =
    GatheringActivityPostDetailResponse(
        post.anchor.id, post.anchor.week.number, post.anchor.createdAt,
        post.authorId.value.takeUnless { authorWithdrawn },
        if (authorWithdrawn) "탈퇴 사용자" else requireNotNull(post.authorName),
        null, post.body, photoUrls, photoReferences, post.likeCount, post.commentCount, post.likedByMe,
    )

private fun GatheringActivityPostPreview.toResponse() = GatheringActivityPostResponse(
    post.anchor.id, post.anchor.week.number, post.anchor.createdAt, post.authorId.value, post.authorName, post.body,
    post.photoPreviewReferences, photoPreviewUrls, post.photoCount, post.likeCount, post.commentCount, post.likedByMe,
)

internal class InvalidActivityRequestException(message: String = "Invalid gathering ID or cursor.") : RuntimeException(message)

internal fun decodeActivityCursor(raw: String, scope: String): GatheringPostAnchor {
    try {
        require(raw.length in 1..512)
        val decoded = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        require(decoded.startsWith(scope))
        val parts = decoded.removePrefix(scope).split('|', limit = 4)
        require(parts.size == 3)
        val week = GatheringWeek(parts[0].toInt())
        val createdAt = Instant.parse(parts[1])
        val id = parts[2].toLong()
        require(createdAt.atOffset(ZoneOffset.UTC).year in 1..9999 && createdAt.nano % 1_000 == 0 && id > 0)
        return GatheringPostAnchor(week, createdAt, id)
    } catch (_: IllegalArgumentException) {
        throw InvalidActivityRequestException()
    } catch (_: DateTimeException) {
        throw InvalidActivityRequestException()
    }
}
