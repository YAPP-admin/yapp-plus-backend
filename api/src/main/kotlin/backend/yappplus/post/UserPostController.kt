package backend.yappplus.post

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.post.application.InvalidCursorException
import backend.yappplus.post.application.PostImageStorageException
import backend.yappplus.post.application.UserPostDetailView
import backend.yappplus.post.application.UserPostListItemView
import backend.yappplus.post.application.UserPostNotFoundException
import backend.yappplus.post.application.UserPostAcknowledgementService
import backend.yappplus.post.application.UserPostService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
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
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant
import java.time.LocalDate

data class UserPostListItemResponse(
    val postId: Long,
    @field:Schema(allowableValues = ["SESSION", "ASSIGNMENT", "OPERATION"])
    val type: String,
    val title: String,
    val createdDate: LocalDate,
    @field:Schema(nullable = true, description = "과제 마감일까지 남은 서울 날짜 기준 일수. 지난 과제는 음수이며 다른 유형은 null")
    val daysUntilDeadline: Long?,
)

data class UserPostListResponse(
    val totalPostCount: Long,
    val items: List<UserPostListItemResponse>,
    val nextCursor: String?,
)

data class UserPostAssignmentResponse(
    val deadlineDate: LocalDate,
    val positions: List<String>,
    val submissionUrl: String,
    val submissionLinkText: String,
)

data class UserPostImageResponse(
    val imageKey: String, val filename: String, val contentType: String, val sizeBytes: Long,
    @field:Schema(description = "본문 최하단 첨부 이미지 표시 순서. 생성·수정 요청 imageKeys 배열의 0 기반 순서")
    val displayOrder: Int, val readUrl: String,
    @field:Schema(description = "이미지 읽기 URL의 만료 시각. 발급 후 최대 5분")
    val readUrlExpiresAt: Instant,
)

data class UserPostDetailResponse(
    val postId: Long,
    @field:Schema(allowableValues = ["SESSION", "ASSIGNMENT", "OPERATION"])
    val type: String,
    val title: String,
    @field:Schema(description = "일반 텍스트 본문 원문. 기존 필드명은 호환을 위해 유지하며 Markdown과 post-image:// 문자열을 해석하지 않는다.")
    val contentMarkdown: String,
    val createdDate: LocalDate,
    @field:Schema(nullable = true, description = "과제 공지에서만 제공하는 제출 정보")
    val assignment: UserPostAssignmentResponse?,
    @field:Schema(description = "본문 최하단에 표시할 첨부 이미지. 저장된 displayOrder 오름차순이며 본문의 이미지 참조와 무관하다.")
    val images: List<UserPostImageResponse>,
    val readCount: Long,
    val read: Boolean,
)

@RestController
@RequestMapping("/api/posts")
@Tag(name = "User Posts", description = "사용자 공지 조회·읽음 처리")
@SecurityRequirement(name = "userBearerAuth")
internal class UserPostController(
    private val service: UserPostService,
    private val acknowledgementService: UserPostAcknowledgementService,
) {
    @PutMapping("/{postId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "사용자 공지 읽음 처리", description = "현재 열람 권한이 있는 공지를 명시적으로 읽음 처리한다. 반복 요청도 성공하며 최초 읽은 시각은 변경하지 않는다.")
    @ApiResponses(ApiResponse(responseCode = "204", description = "읽음 처리 완료. 응답 본문 없음"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "404"))
    fun acknowledge(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "읽음 처리할 공지 ID") @PathVariable postId: Long,
    ) {
        acknowledgementService.acknowledge(userId, postId)
    }

    @GetMapping("/{postId}")
    @Operation(summary = "사용자 공지 상세 조회", description = "현재 열람 권한을 확인해 본문·과제 제출 정보·첨부 이미지를 반환한다. 조회는 읽음 상태를 변경하지 않는다. 이미 발급된 이미지 URL은 탈퇴 후에도 남은 유효 시간 동안 사용할 수 있다.")
    @ApiResponses(ApiResponse(responseCode = "200"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"), ApiResponse(responseCode = "404"), ApiResponse(responseCode = "503"))
    fun detail(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "조회할 공지 ID") @PathVariable postId: Long,
    ): UserPostDetailResponse = service.findDetail(userId, postId).toResponse()

    @GetMapping
    @Operation(summary = "열람 가능한 공지 목록 조회", description = "전체 기수에서 현재 열람 가능한 글을 게시 시각과 ID 역순으로 20개씩 조회한다. 권한이 변하면 첫 페이지부터 다시 조회한다.")
    @ApiResponses(ApiResponse(responseCode = "200"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"))
    fun list(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "공지 유형 필터", schema = Schema(allowableValues = ["ALL", "SESSION", "ASSIGNMENT", "OPERATION"]))
        @RequestParam(defaultValue = "ALL") type: String,
        @RequestParam(required = false) cursor: String?,
    ): UserPostListResponse = service.findList(userId, type, cursor).let { result ->
        UserPostListResponse(result.totalPostCount, result.items.map(UserPostListItemView::toResponse), result.nextCursor)
    }

    @ExceptionHandler(InvalidCursorException::class)
    fun invalidCursor(exception: InvalidCursorException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_CURSOR", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalidRequest(exception: IllegalArgumentException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_REQUEST", exception.message))

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun invalidPostId(exception: MethodArgumentTypeMismatchException) =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_REQUEST", "Invalid postId."))

    @ExceptionHandler(UserPostNotFoundException::class)
    fun notFound(exception: UserPostNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("POST_NOT_FOUND", exception.message))

    @ExceptionHandler(PostImageStorageException::class)
    fun storageFailure(exception: PostImageStorageException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("POST_IMAGE_STORAGE_FAILED", exception.message))
}

private fun UserPostListItemView.toResponse() =
    UserPostListItemResponse(postId, type, title, createdDate, daysUntilDeadline)

private fun UserPostDetailView.toResponse() = UserPostDetailResponse(
    postId, type, title, contentMarkdown, createdDate,
    assignment?.let { UserPostAssignmentResponse(it.deadlineDate, it.positions, it.submissionUrl, it.submissionLinkText) },
    images.map { UserPostImageResponse(it.imageKey, it.filename, it.contentType, it.sizeBytes, it.displayOrder, it.readUrl, it.readUrlExpiresAt) },
    readCount, read,
)
