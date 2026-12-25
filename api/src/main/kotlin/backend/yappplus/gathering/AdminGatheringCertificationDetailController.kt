package backend.yappplus.gathering

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.AdminGatheringCertificationDetail
import backend.yappplus.gathering.application.AdminGatheringCertificationDetailQuery
import backend.yappplus.gathering.application.AdminGatheringCertificationDetailStatus
import backend.yappplus.gathering.application.AdminGatheringCertificationFutureWeekException
import backend.yappplus.gathering.application.AdminGatheringCertificationNotActiveException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.Instant
import org.springframework.web.bind.annotation.RequestParam
import backend.yappplus.gathering.application.AdminGatheringCertificationPostView
import java.util.Base64

internal data class AdminGatheringWeekPostsResponse(
    val items: List<AdminGatheringCertificationRepresentativePostResponse>,
    @field:Schema(nullable = true)
    val nextCursor: String?,
)

internal data class AdminGatheringCertificationDetailResponse(
    val gatheringId: Long,
    val title: String,
    val weekNumber: Int,
    val startsAt: Instant,
    @field:Schema(description = "주차 종료 시각(미포함)")
    val endsAt: Instant,
    val status: AdminGatheringCertificationDetailStatus,
    @field:Schema(nullable = true, description = "삭제되지 않은 최초 등록 글. 인증 글이 없으면 null")
    val representativePost: AdminGatheringCertificationRepresentativePostResponse?,
)

internal data class AdminGatheringCertificationRepresentativePostResponse(
    val id: Long,
    val authorName: String?,
    val createdAt: Instant,
    val body: String?,
    @field:Schema(description = "등록 순서의 읽기 URL. 첫 사진은 대표 사진")
    val photoUrls: List<String>,
    val likeCount: Long,
    @field:Schema(description = "삭제되지 않은 전체 댓글 수")
    val commentCount: Long,
    @field:ArraySchema(maxItems = 20, arraySchema = Schema(description = "삭제되지 않은 최신 댓글 최대 20개"))
    val comments: List<AdminGatheringCertificationCommentResponse>,
)

internal data class AdminGatheringCertificationCommentResponse(val id: Long, val authorName: String?, val body: String)

@RestController
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminGatheringCertificationDetailController(
    private val query: AdminGatheringCertificationDetailQuery,
    private val clock: Clock,
) {
    @GetMapping("/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}")
    @Operation(
        summary = "진행 중이거나 종료된 소모임의 지정 주차 인증 상세 조회",
        description = "모든 백오피스 Staff가 선택 기수와 관계없이 이번 주 또는 종료된 모임의 마지막 활동 주까지 조회한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "주차 상태와 대표 인증 글", content = [Content(schema = Schema(implementation = AdminGatheringCertificationDetailResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST (잘못된 ID, 주차 또는 미래 주차)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_NOT_ACTIVE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun detail(
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
        @Parameter(description = "해당 소모임의 활동 주차", schema = Schema(minimum = "1", maximum = "14"))
        @PathVariable weekNumber: Int,
    ): ResponseEntity<*> {
        if (gatheringId <= 0 || weekNumber !in 1..GatheringWeek.COUNT) return invalidPath()
        return ResponseEntity.ok(query.read(gatheringId, GatheringWeek(weekNumber), clock.instant()).response())
    }

    @GetMapping("/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}/posts")
    @Operation(
        summary = "어드민 주차별 인증 글 목록",
        description = "작성 시각·ID 오름차순으로 20건씩 조회한다. 같은 모임과 주차의 nextCursor를 사용한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "주차별 인증 글 목록", content = [Content(schema = Schema(implementation = AdminGatheringWeekPostsResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST (잘못된 ID, 주차 또는 미래 주차)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_NOT_ACTIVE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun posts(
        @PathVariable gatheringId: Long,
        @PathVariable weekNumber: Int,
        @RequestParam(required = false) cursor: String?,
    ): ResponseEntity<*> {
        if (gatheringId <= 0 || weekNumber !in 1..GatheringWeek.COUNT) return invalidPath()
        val scope = "admin-week-v1|$gatheringId|"
        val after = cursor?.let { decodeActivityCursor(it, scope) }
        if (after != null && after.week.number != weekNumber) return invalidPath()
        val page = query.posts(gatheringId, GatheringWeek(weekNumber), clock.instant(), after)
        val next = page.nextAnchor?.let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                "$scope$weekNumber|${it.createdAt}|${it.id}".toByteArray(Charsets.UTF_8),
            )
        }
        return ResponseEntity.ok(AdminGatheringWeekPostsResponse(page.items.map { it.response() }, next))
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class, InvalidActivityRequestException::class)
    fun invalidPath() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering ID or week.")

    @ExceptionHandler(AdminGatheringCertificationFutureWeekException::class)
    fun futureWeek(failure: AdminGatheringCertificationFutureWeekException) =
        error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, failure.message)

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound(failure: GatheringNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, failure.message)

    @ExceptionHandler(AdminGatheringCertificationNotActiveException::class)
    fun notActive(failure: AdminGatheringCertificationNotActiveException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_NOT_ACTIVE, failure.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(failure: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, failure.message)

    @ExceptionHandler(GatheringPhotoUnavailableException::class)
    fun photoUnavailable(failure: GatheringPhotoUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_PHOTO_UNAVAILABLE, failure.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message ?: status.reasonPhrase))
}

private fun AdminGatheringCertificationDetail.response() = AdminGatheringCertificationDetailResponse(
    gatheringId, title, weekNumber, startsAt, endsAt, status,
    representativePost?.response(),
)

private fun AdminGatheringCertificationPostView.response() = AdminGatheringCertificationRepresentativePostResponse(
    post.id, post.authorName, post.createdAt, post.body, photoUrls, post.likeCount, post.commentCount,
    post.comments.map { AdminGatheringCertificationCommentResponse(it.id, it.authorName, it.body) },
)
