package backend.yappplus.impromptu

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal enum class ImpromptuRecruitmentStatus { RECRUITING, CLOSED }

internal data class ImpromptuDetailResponse(
    val id: Long,
    @field:Schema(nullable = true)
    val thumbnailUrl: String?,
    val recruitmentStatus: ImpromptuRecruitmentStatus,
    val title: String,
    val body: String,
    val startsDate: LocalDate,
    @field:Schema(nullable = true, example = "18:30")
    val startsTime: String?,
    val participantCount: Int,
    val capacity: Int,
    @field:Schema(description = "예정 모집 마감 시각")
    val recruitmentDeadlineAt: Instant,
    @field:Schema(nullable = true, description = "실제 수동 마감 시각. 수동 마감 기록이 없으면 null")
    val manuallyClosedAt: Instant?,
    @field:Schema(nullable = true, description = "현재 참여 중인 조회자에게만 제공")
    val openChatUrl: String?,
)

internal data class ImpromptuParticipantResponse(
    val name: String,
    @field:Schema(nullable = true)
    val position: Position?,
    @get:Schema(name = "isHost", requiredMode = Schema.RequiredMode.REQUIRED)
    val isHost: Boolean,
    @get:Schema(name = "isMe", requiredMode = Schema.RequiredMode.REQUIRED)
    val isMe: Boolean,
    @field:Schema(nullable = true)
    val teamName: String?,
)

internal data class ImpromptuParticipantsResponse(
    val participantCount: Int,
    val capacity: Int,
    val participants: List<ImpromptuParticipantResponse>,
)

internal data class ImpromptuRecordResponse(
    val recordId: Long,
    @field:Schema(nullable = true, description = "탈퇴·제적된 작성자는 null")
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val authorUserId: Long?,
    val authorName: String,
    val createdAt: Instant,
    val body: String,
    val photos: List<ImpromptuThumbnailLinkResponse>,
)

internal data class ImpromptuThumbnailLinkResponse(val url: String, val expiresAt: Instant)

@RestController
@SecurityRequirement(name = "userBearerAuth")
@ApiResponses(
    ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE / MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
)
internal class ImpromptuThumbnailController(private val queries: ImpromptuQueries) {
    @GetMapping("/api/impromptus/{impromptuId}")
    @Operation(summary = "앱 번개 상세 조회", description = "날짜와 관계없이 공개 번개를 조회한다.")
    @ApiResponse(
        responseCode = "200",
        description = "번개 상세",
        content = [Content(schema = Schema(implementation = ImpromptuDetailResponse::class))],
        headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
    )
    fun detail(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable("impromptuId") id: Long,
    ): ResponseEntity<ImpromptuDetailResponse> {
        if (id <= 0) throw InvalidImpromptuException()
        val (row, thumbnailUrl) = queries.detail(UserId(userId), id)
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ImpromptuDetailResponse(
                row.id, thumbnailUrl,
                if (row.closed) ImpromptuRecruitmentStatus.CLOSED else ImpromptuRecruitmentStatus.RECRUITING,
                row.title, row.body, row.startsDate, row.startsTime?.format(START_TIME_FORMAT),
                row.participantCount, row.capacity, row.recruitmentDeadlineAt, row.manuallyClosedAt, row.openChatUrl,
            ),
        )
    }

    @GetMapping("/api/impromptus/{impromptuId}/records")
    @Operation(summary = "앱 번개 기록 목록 조회", description = "COM-04·MEM-05. 공개 번개의 전체 기록을 작성 시각과 기록 ID 오름차순으로 조회한다.")
    @ApiResponse(
        responseCode = "200",
        description = "번개 기록 목록",
        content = [Content(array = ArraySchema(schema = Schema(implementation = ImpromptuRecordResponse::class)))],
        headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
    )
    fun records(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable impromptuId: Long,
    ): ResponseEntity<List<ImpromptuRecordResponse>> {
        if (impromptuId <= 0) throw InvalidImpromptuException()
        val records = queries.records(UserId(userId), impromptuId).map { (row, photos) ->
            ImpromptuRecordResponse(
                row.id, row.authorUserId, row.authorName, row.createdAt, row.body,
                photos.map { ImpromptuThumbnailLinkResponse(it.url, it.expiresAt) },
            )
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(records)
    }

    @GetMapping("/api/impromptus/{id}/participants")
    @Operation(summary = "앱 번개 참여 멤버 조회", description = "공개 번개의 참여 멤버를 방장, 참여 시각, 사용자 ID 순서로 조회한다.")
    @ApiResponse(
        responseCode = "200",
        description = "번개 참여 멤버",
        content = [Content(schema = Schema(implementation = ImpromptuParticipantsResponse::class))],
        headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
    )
    fun participants(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable id: Long,
    ): ResponseEntity<ImpromptuParticipantsResponse> {
        if (id <= 0) throw InvalidImpromptuException()
        val result = queries.participants(UserId(userId), id)
        val participants = result.participants.map {
            ImpromptuParticipantResponse(it.name, it.position, it.isHost, it.userId == userId, it.teamName)
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ImpromptuParticipantsResponse(participants.size, result.capacity, participants))
    }

    private companion object {
        val START_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }

    @GetMapping("/api/impromptus/{id}/thumbnail-image")
    @Operation(summary = "번개 대표 사진 조회 URL 재발급", description = "날짜와 관계없이 공개 번개에 최대 5분 유효한 읽기 URL을 발급한다.")
    @ApiResponse(
        responseCode = "200",
        description = "대표 사진 URL",
        content = [Content(schema = Schema(implementation = ImpromptuThumbnailLinkResponse::class))],
        headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
    )
    fun thumbnail(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @PathVariable id: Long,
    ): ResponseEntity<ImpromptuThumbnailLinkResponse> {
        if (id <= 0) throw InvalidImpromptuException()
        val link = queries.thumbnail(UserId(userId), id)
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ImpromptuThumbnailLinkResponse(link.url, link.expiresAt))
    }

    @ExceptionHandler(InvalidImpromptuException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_IMPROMPTU_REQUEST, "Invalid impromptu ID.")

    @ExceptionHandler(ImpromptuNotFoundException::class)
    fun notFound(e: ImpromptuNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.IMPROMPTU_NOT_FOUND, e.message)

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun unavailable(e: ImpromptuUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.IMPROMPTU_UNAVAILABLE, e.message)

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(e: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, e.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(e: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, e.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

@Configuration(proxyBeanMethods = false)
internal class ImpromptuQueryConfiguration {
    @Bean
    fun impromptuQueries(
        persistence: ImpromptuQueryPort,
        approval: MemberApprovalAccessService,
        photos: GatheringPhotoReadPort,
        clock: Clock,
    ) = ImpromptuQueries(persistence, approval, photos, clock)
}
