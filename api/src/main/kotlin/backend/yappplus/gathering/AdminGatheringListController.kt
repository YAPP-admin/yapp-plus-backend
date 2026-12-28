package backend.yappplus.gathering

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.AdminGatheringAnchor
import backend.yappplus.gathering.application.AdminGatheringListCriteria
import backend.yappplus.gathering.application.AdminGatheringListEntry
import backend.yappplus.gathering.application.AdminGatheringList
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.gathering.application.AdminGatheringTab
import backend.yappplus.gathering.application.GatheringPersistenceException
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
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.security.MessageDigest
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64

internal data class AdminGatheringListResponse(
    val items: List<AdminGatheringRowResponse>,
    @field:Schema(description = "이름 검색을 반영한 운영 중 탭의 전체 건수")
    val operatingCount: Long,
    @field:Schema(description = "이름 검색을 반영한 종료 탭의 전체 건수")
    val endedCount: Long,
    @field:Schema(description = "다음 페이지 커서. 마지막 페이지는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val nextCursor: String?,
)

internal data class AdminGatheringRowResponse(
    val id: Long,
    val title: String,
    @field:Schema(description = "모임장 이름. 이름이 비식별화된 경우 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val leaderName: String?,
    @field:Schema(description = "모임장을 포함한 현재 인원")
    val participantCount: Int,
    @field:Schema(description = "모임장을 포함한 정원")
    val capacity: Int?,
    val status: GatheringState,
    @field:Schema(type = "string", format = "date-time")
    val createdAt: Instant,
    @field:Schema(type = "string", format = "date-time")
    val recruitmentClosesAt: Instant,
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val participationTarget: AdminGatheringParticipationTargetResponse?,
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED, description = "활동 중인 모임의 이번 주 인증 상태")
    val currentWeekStatus: backend.yappplus.gathering.application.GatheringCertificationStatus?,
    val openingGenerationId: Long?,
    val startDate: java.time.LocalDate?,
    val endDate: java.time.LocalDate?,
    val description: String?,
    val openChatUrl: String?,
    @field:Schema(description = "수정 요청에 재사용할 원본 대표 이미지 참조")
    val thumbnailReference: String?,
    @field:Schema(description = "표시용 HTTPS URL. 비공개 이미지는 5분간 유효하며 조회할 수 없으면 null", nullable = true)
    val thumbnailUrl: String?,
)

@RestController
@Tag(name = "Admin Gathering", description = "어드민 소모임 목록")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminGatheringListController(
    private val gatherings: AdminGatheringList,
    private val clock: Clock,
    private val thumbnails: GatheringThumbnailUrls,
) {
    @Operation(
        summary = "어드민 소모임 목록 조회",
        description = "선택한 기수에 개설된 소모임과 개설 기수가 불명확한 기존 소모임을 20건씩 조회한다. " +
            "운영 중 탭은 활동 중이 시작 전보다 먼저 오며 각 그룹은 생성 시각·ID 내림차순이다. " +
            "종료 탭은 종료·반려를 생성 시각·ID 내림차순으로 반환한다. " +
            "이름 검색은 양쪽 탭 집계에 반영하며 목록에는 선택한 탭의 결과만 반환한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = AdminGatheringListResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    @GetMapping("/api/admin/gatherings")
    fun list(
        @Parameter(description = "사이드바에서 선택한 기수 ID", schema = Schema(minimum = "1"))
        @RequestParam generationId: Long,
        @Parameter(description = "운영 중(OPERATING, 기본값) 또는 종료(ENDED)")
        @RequestParam(defaultValue = "OPERATING") tab: AdminGatheringTab,
        @Parameter(description = "소모임 이름 또는 모임장 이름의 부분 문자열. 앞뒤 공백과 대소문자를 무시한다.", schema = Schema(maxLength = 100))
        @RequestParam(required = false) query: String?,
        @Parameter(description = "같은 기수·탭·검색어의 이전 응답 nextCursor", schema = Schema(maxLength = 256))
        @RequestParam(required = false) cursor: String?,
    ): AdminGatheringListResponse {
        val keyword = query.orEmpty().trim()
        if (generationId <= 0 || keyword.length > 100 || '\u0000' in keyword) throw InvalidAdminGatheringListRequest()
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val scope = cursorScope(generationId, tab, keyword)
        val previous = cursor?.let { decode(it, scope, now) }
        val asOf = previous?.asOf ?: now
        val result = gatherings.list(AdminGatheringListCriteria(generationId, tab, keyword, asOf, previous?.anchor))
        val next = result.nextAnchor?.let { anchor ->
            val payload = "$scope|$asOf|${anchor.active}|${anchor.createdAt}|${anchor.id}"
            Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))
        }
        return AdminGatheringListResponse(
            result.items.map { it.toResponse(thumbnails) }, result.operatingCount, result.endedCount, next,
        )
    }

    @ExceptionHandler(
        InvalidAdminGatheringListRequest::class,
        MissingServletRequestParameterException::class,
        MethodArgumentTypeMismatchException::class,
    )
    fun invalidRequest() = ResponseEntity.badRequest().body(
        ErrorResponse(ApiErrorCode.INVALID_GATHERING_REQUEST.name, "Invalid generation, tab, query or cursor."),
    )

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse(ApiErrorCode.GATHERING_UNAVAILABLE.name, exception.message))
}

private fun AdminGatheringListEntry.toResponse(thumbnails: GatheringThumbnailUrls) = AdminGatheringRowResponse(
    id, title, leaderName, participantCount, capacity, state, createdAt, recruitmentClosesAt,
    participationTarget?.toResponse(), currentWeekStatus,
    openingGenerationId, startDate, endDate, description, openChatUrl, thumbnailReference,
    thumbnailReference?.let(thumbnails::resolve)?.takeIf { it.isNotEmpty() },
)

private class InvalidAdminGatheringListRequest : RuntimeException()

private data class AdminGatheringCursor(val asOf: Instant, val anchor: AdminGatheringAnchor)

private fun cursorScope(generationId: Long, tab: AdminGatheringTab, query: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest("admin-gatherings-v1|$generationId|$tab|$query".toByteArray(Charsets.UTF_8)),
    )

private fun decode(raw: String, scope: String, now: Instant): AdminGatheringCursor {
    try {
        require(raw.length in 1..256)
        val parts = Base64.getUrlDecoder().decode(raw).toString(Charsets.UTF_8).split('|', limit = 6)
        require(parts.size == 5 && parts[0] == scope)
        val asOf = Instant.parse(parts[1])
        val active = parts[2].toBooleanStrict()
        val createdAt = Instant.parse(parts[3])
        val id = parts[4].toLong()
        require(createdAt.atOffset(ZoneOffset.UTC).year in 1..9999 && createdAt <= asOf && asOf <= now && id > 0)
        return AdminGatheringCursor(asOf, AdminGatheringAnchor(active, createdAt, id))
    } catch (_: IllegalArgumentException) {
        throw InvalidAdminGatheringListRequest()
    } catch (_: DateTimeException) {
        throw InvalidAdminGatheringListRequest()
    }
}
