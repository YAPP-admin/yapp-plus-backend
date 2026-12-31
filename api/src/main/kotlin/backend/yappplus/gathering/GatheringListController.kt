package backend.yappplus.gathering

import backend.yappplus.gathering.application.AllGatheringCard
import backend.yappplus.gathering.application.AllGatheringQueries
import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringListKind

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.gathering.application.GatheringSummary
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.impromptu.application.ImpromptuCard
import backend.yappplus.impromptu.application.ImpromptuListKey
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64

internal const val GATHERING_THUMBNAIL_DESCRIPTION =
    "별도 인증 헤더 없이 표시하는 절대 HTTPS URL. 저장 키의 서명 URL은 최대 5분 유효하며 API 재조회로 갱신한다. " +
        "변환할 수 없으면 빈 문자열을 반환하며 앱은 기본 이미지를 표시한다."
internal const val GATHERING_THUMBNAIL_EXAMPLE = "https://images.example.com/gatherings/reading-club.jpg"

internal enum class GatheringListFilter { ALL, GATHERING, IMPROMPTU }

internal enum class GatheringCardType { GATHERING, IMPROMPTU }

internal enum class GatheringRecruitmentStatus { RECRUITING, CLOSED }

@Schema(
    oneOf = [GatheringCardResponse::class, ImpromptuCardResponse::class],
    discriminatorProperty = "type",
    discriminatorMapping = [
        DiscriminatorMapping(value = "GATHERING", schema = GatheringCardResponse::class),
        DiscriminatorMapping(value = "IMPROMPTU", schema = ImpromptuCardResponse::class),
    ],
)
internal sealed interface AppGatheringCard

internal data class GatheringListResponse(
    @field:Schema(description = "모임 카드 목록", requiredMode = Schema.RequiredMode.REQUIRED)
    val items: List<AppGatheringCard>,
    @field:Schema(description = "다음 페이지 커서. 마지막 페이지는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val nextCursor: String?,
)

internal data class GatheringCardResponse(
    val type: GatheringCardType,
    @field:Schema(description = "type과 함께 카드를 식별하는 모임 ID")
    val id: Long,
    val title: String,
    val subtitle: String,
    @field:Schema(
        description = GATHERING_THUMBNAIL_DESCRIPTION,
        example = GATHERING_THUMBNAIL_EXAMPLE,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val thumbnailReference: String,
    val recruitmentStatus: GatheringRecruitmentStatus,
    @field:Schema(description = "카드 날짜의 기준이 되는 모집 마감 시각(UTC)", type = "string", format = "date-time")
    val recruitmentClosesAt: Instant,
    @field:Schema(description = "모임장을 포함한 현재 인원")
    val participantCount: Int,
    @field:Schema(description = "모임장을 포함한 정원")
    val capacity: Int?,
    val status: GatheringState,
    val startDate: java.time.LocalDate,
    val endDate: java.time.LocalDate,
    val openChatUrl: String?,
) : AppGatheringCard

internal data class ImpromptuCardResponse(
    @field:Schema(allowableValues = ["IMPROMPTU"])
    val type: GatheringCardType,
    val id: Long,
    @field:Schema(nullable = true, description = "최대 5분 유효한 사진 조회 URL")
    val thumbnailUrl: String?,
    val recruitmentStatus: GatheringRecruitmentStatus,
    val title: String,
    val body: String,
    val startsDate: LocalDate,
    @field:Schema(nullable = true, example = "18:30")
    val startsTime: String?,
    val participantCount: Int,
    val capacity: Int,
) : AppGatheringCard

@RestController
@Tag(name = "User Gathering", description = "앱 모임 목록")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringListController(
    private val queries: GatheringQueries,
    private val clock: Clock,
    private val thumbnails: GatheringThumbnailUrls,
    private val impromptus: ImpromptuQueries,
    private val allGatherings: AllGatheringQueries,
) {
    @GetMapping("/api/gatherings")
    @Operation(
        summary = "앱 모임 목록 조회",
        description = "승인·미탈퇴 사용자가 조회한다. ALL은 소모임과 아직 시작하지 않은 공개 번개를 합쳐 최대 20건 반환한다. " +
            "ALL은 KST 기준 소모임 활동 시작일·번개 개최일 내림차순이며, 같은 날짜는 소모임 우선, 유형 안에서는 ID 오름차순이다. " +
            "변경 전 발급된 ALL 커서는 기존 소모임 목록을 이어 조회한다. " +
            "소모임(GATHERING) 필터에도 시작 전·진행 중·종료된 신규 소모임을 모두 포함한다. " +
            "모집 중 우선, 각 모집 상태에서 마감 시각·유형·ID 오름차순이다. 상태 필터와 모집 표시는 첫 페이지의 기준 시각을 사용한다. " +
            "IMPROMPTU는 아직 시작하지 않은 공개 번개를 생성 최신순으로 반환한다. 두 필터에서 시작 시간 미정 번개는 개최일 다음 날 00:00(KST)부터 제외한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = GatheringListResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "MEMBER_APPROVAL_CHECK_UNAVAILABLE / GATHERING_UNAVAILABLE / IMPROMPTU_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun list(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "전체(ALL, 기본값), 소모임(GATHERING) 또는 번개(IMPROMPTU)")
        @RequestParam(defaultValue = "ALL") filter: GatheringListFilter,
        @Parameter(description = "같은 사용자·필터의 이전 응답 nextCursor", schema = Schema(maxLength = 512))
        @RequestParam(required = false) cursor: String?,
        @Parameter(
            description = "번개 필터의 페이지 크기. 기본 20, 1~100",
            schema = Schema(type = "integer", defaultValue = "20", minimum = "1", maximum = "100"),
        )
        @RequestParam(required = false) size: String?,
    ): GatheringListResponse {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        if (filter == GatheringListFilter.IMPROMPTU) {
            val limit = if (size == null) 20 else size.toIntOrNull()?.takeIf { it in 1..100 }
                ?: throw InvalidGatheringCursorException()
            val scope = "impromptu-list-v1|$userId"
            val pageCursor = cursor?.let { decodeImpromptuCursor(it, scope, now) }
            val asOf = pageCursor?.asOf ?: now
            val page = impromptus.list(UserId(userId), now, asOf, pageCursor?.key, limit)
            val next = page.nextKey?.let { key ->
                Base64.getUrlEncoder().withoutPadding().encodeToString(
                    "$scope|$asOf|${key.createdAt}|${key.closed}|${key.startsDate}|${key.startsTime ?: ""}|${key.id}"
                        .toByteArray(Charsets.UTF_8),
                )
            }
            return GatheringListResponse(page.items.map { it.toResponse() }, next)
        }
        val scope = "gathering-list-v1|$userId|$filter"
        if (filter == GatheringListFilter.ALL && (cursor == null || !cursorBody(cursor).startsWith("$scope|"))) {
            val mixedScope = "gathering-all-v2|$userId"
            val pageCursor = cursor?.let { decodeAllCursor(it, mixedScope, now) }
            val asOf = pageCursor?.asOf ?: now
            val page = allGatherings.list(UserId(userId), now, asOf, pageCursor?.key)
            val items = page.items.map { item ->
                when (item) {
                    is AllGatheringCard.Gathering -> item.summary.toCard(thumbnails)
                    is AllGatheringCard.Impromptu -> item.card.toResponse()
                }
            }
            val next = page.next?.let { key ->
                Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("$mixedScope|$asOf|${key.date}|${key.kind}|${key.id}".toByteArray(Charsets.UTF_8))
            }
            return GatheringListResponse(items, next)
        }
        val pageCursor = cursor?.let { decodeCursor(it, scope, now) }
        val asOf = pageCursor?.asOf ?: now
        val page = queries.appRecruitmentPage(
            UserId(userId), asOf, pageCursor?.anchor, onlyRecruitingOrActive = filter == GatheringListFilter.GATHERING,
        )
        val nextCursor = page.nextAnchor?.let { anchor ->
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString("$scope|$asOf|${anchor.closesAt}|${anchor.id}".toByteArray(Charsets.UTF_8))
        }
        return GatheringListResponse(page.items.map { it.toCard(thumbnails) }, nextCursor)
    }

    @ExceptionHandler(InvalidGatheringCursorException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid filter, cursor or page size.")

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun impromptuUnavailable(exception: ImpromptuUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.IMPROMPTU_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private fun GatheringSummary.toCard(thumbnails: GatheringThumbnailUrls): GatheringCardResponse {
    val definition = gathering.definition
    return GatheringCardResponse(
        GatheringCardType.GATHERING, gathering.id, definition.title, definition.subtitle,
        thumbnails.resolve(definition.thumbnailReference),
        if (state == GatheringState.RECRUITING) GatheringRecruitmentStatus.RECRUITING else GatheringRecruitmentStatus.CLOSED,
        definition.recruitmentClosesAt, participantCount, definition.capacity,
        state, definition.recruitmentClosesAt.atZone(java.time.ZoneId.of("Asia/Seoul")).toLocalDate(),
        gathering.activityEndsAt.atZone(java.time.ZoneId.of("Asia/Seoul")).toLocalDate().minusDays(1), definition.openChatUrl,
    )
}

private data class GatheringPageCursor(val asOf: Instant, val anchor: GatheringRecruitmentAnchor)

private class InvalidGatheringCursorException : RuntimeException()

private fun cursorBody(raw: String): String = try {
    require(raw.length in 1..512)
    String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
} catch (_: IllegalArgumentException) {
    throw InvalidGatheringCursorException()
}

private data class AllGatheringCursor(val asOf: Instant, val key: GatheringDateKey)

private fun decodeAllCursor(raw: String, scope: String, now: Instant): AllGatheringCursor {
    try {
        val decoded = cursorBody(raw)
        val prefix = "$scope|"
        require(decoded.startsWith(prefix))
        val parts = decoded.removePrefix(prefix).split('|', limit = 5)
        require(parts.size == 4)
        val asOf = cursorInstant(parts[0])
        val date = LocalDate.parse(parts[1])
        val kind = GatheringListKind.valueOf(parts[2])
        val id = parts[3].toLong()
        require(asOf <= now && date.year in 1..9999 && id > 0)
        return AllGatheringCursor(asOf, GatheringDateKey(date, kind, id))
    } catch (_: IllegalArgumentException) {
        throw InvalidGatheringCursorException()
    } catch (_: DateTimeException) {
        throw InvalidGatheringCursorException()
    }
}

private fun decodeCursor(raw: String, scope: String, now: Instant): GatheringPageCursor {
    try {
        require(raw.length in 1..512)
        val decoded = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        val prefix = "$scope|"
        require(decoded.startsWith(prefix))
        val parts = decoded.removePrefix(prefix).split('|', limit = 4)
        require(parts.size == 3)
        val asOf = cursorInstant(parts[0])
        val closesAt = cursorInstant(parts[1])
        val id = parts[2].toLong()
        require(asOf <= now && id > 0)
        return GatheringPageCursor(asOf, GatheringRecruitmentAnchor(closesAt, id))
    } catch (_: IllegalArgumentException) {
        throw InvalidGatheringCursorException()
    } catch (_: DateTimeException) {
        throw InvalidGatheringCursorException()
    }
}

private fun cursorInstant(value: String): Instant = Instant.parse(value).also {
    require(it.atOffset(ZoneOffset.UTC).year in 1..9999 && it.nano % 1_000 == 0)
}

private fun ImpromptuCard.toResponse() = ImpromptuCardResponse(
    GatheringCardType.IMPROMPTU, row.key.id, thumbnailUrl,
    if (row.key.closed) GatheringRecruitmentStatus.CLOSED else GatheringRecruitmentStatus.RECRUITING,
    row.title, row.body, row.key.startsDate, row.key.startsTime?.toString(),
    row.participantCount, row.capacity,
)

private data class ImpromptuPageCursor(val asOf: Instant, val key: ImpromptuListKey)

private fun decodeImpromptuCursor(raw: String, scope: String, now: Instant): ImpromptuPageCursor {
    try {
        require(raw.length in 1..512)
        val decoded = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        val prefix = "$scope|"
        require(decoded.startsWith(prefix))
        val parts = decoded.removePrefix(prefix).split('|', limit = 7)
        require(parts.size == 6)
        val asOf = cursorInstant(parts[0])
        val createdAt = cursorInstant(parts[1])
        val closed = parts[2].toBooleanStrict()
        val date = LocalDate.parse(parts[3])
        val time = parts[4].takeIf(String::isNotEmpty)?.let(LocalTime::parse)
        val id = parts[5].toLong()
        require(createdAt <= asOf && asOf <= now && id > 0 && date.year in 1..9999)
        return ImpromptuPageCursor(asOf, ImpromptuListKey(createdAt, closed, date, time, id))
    } catch (_: IllegalArgumentException) {
        throw InvalidGatheringCursorException()
    } catch (_: DateTimeException) {
        throw InvalidGatheringCursorException()
    }
}
