package backend.yappplus.post

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.post.application.AdminPostDetail
import backend.yappplus.post.application.AdminPostListItem
import backend.yappplus.post.application.AdminPostNotFoundException
import backend.yappplus.post.application.AdminPostRecipient
import backend.yappplus.post.application.AdminPostService
import backend.yappplus.post.application.CreateAdminPostCommand
import backend.yappplus.post.application.EmptyPostAudienceException
import backend.yappplus.post.application.InvalidCursorException
import backend.yappplus.post.application.InvalidPostImageException
import backend.yappplus.post.application.PostQueryUnavailableException
import backend.yappplus.post.application.PostQueryFailedException
import backend.yappplus.post.application.PostIdempotencyConflictException
import backend.yappplus.post.application.PostGenerationNotFoundException
import backend.yappplus.post.application.PostImageStorageException
import backend.yappplus.post.application.PostImageConflictException
import backend.yappplus.post.application.PresignPostImageCommand
import backend.yappplus.post.application.UpdateAdminPostCommand
import backend.yappplus.user.Position
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.LocalDate

data class PresignPostImageRequest(
    val filename: String,
    val contentType: String,
    val sizeBytes: Long,
    @field:Schema(description = "Base64 encoded SHA-256 checksum")
    val checksumSha256: String,
)

data class PresignPostImageResponse(
    val imageKey: String,
    val uploadUrl: String,
    val signedHeaders: Map<String, String>,
    val expiresAt: Instant,
)

enum class PostAudienceRequestType { GROUP, POSITION }

data class PostAudienceRequest(
    val type: PostAudienceRequestType,
    val target: AudienceGroup? = null,
    @field:JsonSetter(nulls = Nulls.FAIL, contentNulls = Nulls.FAIL)
    @field:ArraySchema(arraySchema = Schema(description = "POSITION 대상 직군. 생략·빈 배열·ALL은 전체 직군이다. ALL과 개별 직군을 함께 보내도 전체로 처리하며 저장·응답은 실제 직군 목록으로 정규화한다. GROUP은 생략 또는 빈 배열만 허용한다."))
    val positions: Set<PostAudiencePosition> = emptySet(),
) {
    fun toDomain(): PostAudience = when (type) {
        PostAudienceRequestType.GROUP -> {
            require(positions.isEmpty()) { "GROUP audience must not contain positions." }
            GroupAudience(requireNotNull(target) { "GROUP audience requires target." })
        }
        PostAudienceRequestType.POSITION -> {
            require(target == null) { "POSITION audience must not contain a group target." }
            AssignmentAudience(
                if (positions.isEmpty() || PostAudiencePosition.ALL in positions) Position.entries.toSet()
                else positions.map { Position.valueOf(it.name) }.toSet(),
            )
        }
    }
}

data class AssignmentPostRequest(
    val deadlineDate: LocalDate,
    val submissionUrl: String,
    val submissionLinkText: String,
) {
    fun toDomain() = AssignmentPostDetails(deadlineDate, submissionUrl, submissionLinkText)
}

data class CreateAdminPostRequest(
    val type: String,
    val audience: PostAudienceRequest,
    val title: String,
    @field:Schema(description = "일반 텍스트 본문 원문. 기존 필드명은 호환을 위해 유지하며 Markdown과 post-image:// 문자열을 해석하지 않는다.")
    val contentMarkdown: String,
    @field:ArraySchema(arraySchema = Schema(description = "본문과 독립적인 하단 첨부 이미지 키. 중복 없이 최대 20개이며 배열 순서대로 displayOrder=0부터 저장한다."), maxItems = 20, uniqueItems = true)
    val imageKeys: List<String> = emptyList(),
    val assignment: AssignmentPostRequest? = null,
)

data class UpdateAdminPostRequest(
    val title: String,
    @field:Schema(description = "일반 텍스트 본문 원문. 기존 필드명은 호환을 위해 유지하며 Markdown과 post-image:// 문자열을 해석하지 않는다.")
    val contentMarkdown: String,
    @field:ArraySchema(arraySchema = Schema(description = "본문과 독립적인 하단 첨부 이미지 키. 중복 없이 최대 20개이며 배열 순서대로 displayOrder=0부터 저장한다."), maxItems = 20, uniqueItems = true)
    val imageKeys: List<String> = emptyList(),
)

data class CreatedPostResponse(val postId: Long)

data class PostAudienceResponse(val type: String, val target: AudienceGroup?, val positions: Set<Position>)
data class PostImageResponse(val imageKey: String, val filename: String, val contentType: String, val sizeBytes: Long,
    @field:Schema(description = "본문 최하단 첨부 이미지 표시 순서. 생성·수정 요청 imageKeys 배열의 0 기반 순서")
    val displayOrder: Int, val readUrl: String?)
data class AssignmentPostResponse(val deadlineDate: LocalDate, val daysUntilDeadline: Long, val submissionUrl: String, val submissionLinkText: String)

data class AdminPostListItemResponse(
    val postId: Long,
    val title: String,
    val publishedAt: Instant,
    val type: String,
    val audience: PostAudienceResponse,
    val recipientCount: Long,
    val readCount: Long,
    val deadlineDate: LocalDate?,
    val daysUntilDeadline: Long?,
)

data class AdminPostListResponse(val totalPostCount: Long, val items: List<AdminPostListItemResponse>, val nextCursor: String?)

data class AdminPostDetailResponse(
    val postId: Long,
    val title: String,
    @field:Schema(description = "일반 텍스트 본문 원문. 기존 필드명은 호환을 위해 유지하며 Markdown과 post-image:// 문자열을 해석하지 않는다.")
    val contentMarkdown: String,
    val type: String,
    val audience: PostAudienceResponse,
    val createdAt: Instant,
    val publishedAt: Instant,
    val updatedAt: Instant,
    val recipientCount: Long,
    val readCount: Long,
    val assignment: AssignmentPostResponse?,
    @field:Schema(description = "본문 최하단에 표시할 첨부 이미지. 저장된 displayOrder 오름차순이며 본문의 이미지 참조와 무관하다.")
    val images: List<PostImageResponse>,
)

data class AdminPostRecipientResponse(
    val userId: Long,
    val name: String,
    val generationNumber: Int?,
    val position: Position?,
    val read: Boolean,
    val readAt: Instant?,
)

data class AdminPostRecipientListResponse(
    val asOf: Instant,
    val recipientCount: Long,
    val readCount: Long,
    val items: List<AdminPostRecipientResponse>,
    val nextCursor: String?,
)

@RestController
@RequestMapping("/api/admin/generations/{generationId}")
@Tag(name = "Admin Posts", description = "기수별 어드민 공지 작성·조회·수정·삭제")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminPostController(private val service: AdminPostService) {
    @PostMapping("/post-images/presign")
    @Operation(summary = "공지 이미지 업로드 URL 발급", description = "5분 동안 유효한 AWS S3 presigned PUT URL을 발급한다.")
    @ApiResponses(ApiResponse(responseCode = "200"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "503"))
    fun presign(
        @PathVariable generationId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long,
        @RequestBody request: PresignPostImageRequest,
    ): PresignPostImageResponse = service.presignImage(
        PresignPostImageCommand(generationId, actorStaffId, request.filename, request.contentType, request.sizeBytes, request.checksumSha256),
    ).let { PresignPostImageResponse(it.imageKey, it.uploadUrl, it.requiredHeaders, it.expiresAt) }

    @PostMapping("/posts")
    @Operation(summary = "공지 작성", description = "Idempotency-Key로 즉시 게시하고 발행 당시 열람자의 공지 앱 푸시 작업을 원자적으로 저장한다. 일반 공지의 PLAYER 대상과 과제 공지에는 같은 기수의 승인된 앱 STAFF도 포함한다. 201은 FCM 수락·단말 표시를 뜻하지 않는다. 푸시 data의 postId로 사용자 상세로 이동하며 일반 알림 목록에는 포함되지 않는다.")
    @ApiResponses(ApiResponse(responseCode = "201"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "409"), ApiResponse(responseCode = "503"))
    fun create(
        @PathVariable generationId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long,
        @Parameter(required = true) @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: CreateAdminPostRequest,
    ): ResponseEntity<CreatedPostResponse> {
        val postId = service.create(
            CreateAdminPostCommand(
                generationId, actorStaffId, idempotencyKey, PostCategoryCode(request.type), request.audience.toDomain(),
                request.title, request.contentMarkdown, request.imageKeys, request.assignment?.toDomain(),
            ),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(CreatedPostResponse(postId))
    }

    @GetMapping("/posts")
    @Operation(summary = "공지 목록 조회", description = "20개 고정 크기로 최신 공지를 cursor 조회한다. 수신자·읽음 수는 현재 열람 가능한 회원 기준이다.")
    @ApiResponses(ApiResponse(responseCode = "200", description = "공지 조회 성공"),
        ApiResponse(responseCode = "500", description = "POST_QUERY_FAILED: 공지 조회 처리 실패"),
        ApiResponse(responseCode = "503", description = "POST_QUERY_UNAVAILABLE: 공지 조회 리소스 일시 장애"))
    fun list(
        @PathVariable generationId: Long,
        @RequestParam(defaultValue = "ALL") type: String,
        @RequestParam(required = false) cursor: String?,
    ): AdminPostListResponse {
        require(type in setOf("ALL", "SESSION", "ASSIGNMENT", "OPERATION")) { "Unsupported post type filter." }
        val category = type.takeUnless { it == "ALL" }?.let(::PostCategoryCode)
        val result = service.findList(generationId, category, cursor)
        return AdminPostListResponse(
            result.totalPostCount,
            result.items.map { it.toResponse(service) },
            result.nextCursor,
        )
    }

    @GetMapping("/posts/{postId}")
    @Operation(summary = "공지 일반 상세 조회", description = "수신자·읽음 수는 현재 열람 가능한 회원 기준이다.")
    @ApiResponses(ApiResponse(responseCode = "200", description = "공지 조회 성공"),
        ApiResponse(responseCode = "500", description = "POST_QUERY_FAILED: 공지 조회 처리 실패"),
        ApiResponse(responseCode = "503", description = "POST_QUERY_UNAVAILABLE: 공지 조회 리소스 일시 장애"))
    fun detail(@PathVariable generationId: Long, @PathVariable postId: Long): AdminPostDetailResponse =
        service.findDetail(generationId, postId).toResponse(service)

    @GetMapping("/posts/{postId}/recipients")
    @Operation(summary = "공지 수신자·읽음 현황 조회", description = "첫 페이지의 asOf는 읽음 시각만 고정한다. 현재 열람 가능한 회원을 읽은 시각 오름차순, userId 오름차순으로 조회한다. 자격이 변하면 첫 페이지부터 다시 조회한다. ALL_USERS의 이름·최신 기수·직군은 현재 값이며 무 Membership이면 기수·직군이 null이다.")
    fun recipients(
        @PathVariable generationId: Long,
        @PathVariable postId: Long,
        @RequestParam(required = false) cursor: String?,
    ): AdminPostRecipientListResponse {
        val result = service.findRecipients(generationId, postId, cursor)
        return AdminPostRecipientListResponse(
            result.asOf, result.recipientCount, result.readCount, result.items.map(AdminPostRecipient::toResponse), result.nextCursor,
        )
    }

    @PatchMapping("/posts/{postId}")
    @Operation(summary = "공지 제목·본문·이미지 수정", description = "수정 때 앱 푸시를 다시 보내지 않고 최초 발행 푸시 제목도 바꾸지 않는다.")
    @ApiResponses(ApiResponse(responseCode = "200", description = "공지 조회 성공"),
        ApiResponse(responseCode = "500", description = "POST_QUERY_FAILED: 공지 조회 처리 실패"),
        ApiResponse(responseCode = "503", description = "POST_QUERY_UNAVAILABLE: 공지 조회 리소스 일시 장애"))
    fun update(
        @PathVariable generationId: Long,
        @PathVariable postId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long,
        @RequestBody request: UpdateAdminPostRequest,
    ): AdminPostDetailResponse {
        service.update(UpdateAdminPostCommand(generationId, postId, actorStaffId, request.title, request.contentMarkdown, request.imageKeys))
        return service.findDetail(generationId, postId).toResponse(service)
    }

    @DeleteMapping("/posts/{postId}")
    @Operation(summary = "공지 삭제", description = "공지 열람과 아직 시작하지 않은 앱 푸시·실패 재시도를 중단한다. 이미 수락된 푸시는 유지하며 외부 호출과 삭제가 경합하면 삭제 후 수락될 수 있다. 204는 논리 삭제 완료를 뜻하며 S3 버전 정리는 재시도될 수 있다.")
    @ApiResponses(ApiResponse(responseCode = "204"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "404"))
    fun delete(
        @PathVariable generationId: Long,
        @PathVariable postId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long,
    ): ResponseEntity<Void> {
        service.delete(generationId, postId, actorStaffId)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(PostQueryUnavailableException::class)
    fun queryUnavailable(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse("POST_QUERY_UNAVAILABLE", "공지 조회를 일시적으로 처리할 수 없습니다."))

    @ExceptionHandler(PostQueryFailedException::class)
    fun queryFailed(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ErrorResponse("POST_QUERY_FAILED", "공지 조회 처리 중 오류가 발생했습니다."))

    @ExceptionHandler(AdminPostNotFoundException::class)
    fun notFound(exception: AdminPostNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("POST_NOT_FOUND", exception.message))

    @ExceptionHandler(PostGenerationNotFoundException::class)
    fun generationNotFound(exception: PostGenerationNotFoundException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(InvalidCursorException::class)
    fun invalidCursor(exception: InvalidCursorException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_CURSOR", exception.message))

    @ExceptionHandler(InvalidPostImageException::class)
    fun invalidImage(exception: InvalidPostImageException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_IMAGE", exception.message))

    @ExceptionHandler(EmptyPostAudienceException::class)
    fun emptyAudience(exception: EmptyPostAudienceException) = ResponseEntity.badRequest().body(ErrorResponse("EMPTY_POST_AUDIENCE", exception.message))

    @ExceptionHandler(PostIdempotencyConflictException::class)
    fun idempotencyConflict(exception: PostIdempotencyConflictException) = ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("POST_IDEMPOTENCY_CONFLICT", exception.message))

    @ExceptionHandler(PostImageConflictException::class)
    fun imageConflict(exception: PostImageConflictException) = ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("POST_IMAGE_CONFLICT", exception.message))

    @ExceptionHandler(PostImageStorageException::class)
    fun storageFailure(exception: PostImageStorageException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("POST_IMAGE_STORAGE_FAILED", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalidRequest(exception: IllegalArgumentException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_REQUEST", exception.message))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadableRequest() = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_REQUEST", "Invalid post request body."))
}

private fun PostAudience.toResponse() = when (this) {
    is GroupAudience -> PostAudienceResponse("GROUP", target, emptySet())
    is AssignmentAudience -> PostAudienceResponse("POSITION", null, positions)
}

private fun AdminPostListItem.toResponse(service: AdminPostService) = AdminPostListItemResponse(
    postId, title, createdAt, categoryCode.value, audience.toResponse(), recipientCount, readCount, deadlineDate,
    deadlineDate?.let(service::dDay),
)

private fun AdminPostDetail.toResponse(service: AdminPostService): AdminPostDetailResponse {
    val assignment = post.assignmentDetails?.let {
        AssignmentPostResponse(it.deadlineDate, service.dDay(it.deadlineDate), it.submissionUrl, it.submissionLinkText)
    }
    return AdminPostDetailResponse(
        requireNotNull(post.id).value, post.title, post.contentMarkdown, post.categoryCode.value, post.audience.toResponse(),
        post.createdAt, post.publishedAt, post.updatedAt, recipientCount, readCount, assignment,
        post.images.map { PostImageResponse(it.storageKey, it.originalFilename, it.contentType, it.sizeBytes, it.displayOrder, imageUrls[it.storageKey]) },
    )
}

private fun AdminPostRecipient.toResponse() = AdminPostRecipientResponse(userId, name, generationNumber, position, read, readAt)
