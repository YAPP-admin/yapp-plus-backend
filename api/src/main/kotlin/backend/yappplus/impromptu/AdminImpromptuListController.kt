package backend.yappplus.impromptu

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.impromptu.application.AdminImpromptuKey
import backend.yappplus.impromptu.application.AdminImpromptuList
import backend.yappplus.impromptu.application.AdminImpromptuListPort
import backend.yappplus.impromptu.application.AdminImpromptuTab
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64

@Configuration(proxyBeanMethods = false)
internal class AdminImpromptuListConfiguration {
    @Bean
    fun adminImpromptuList(port: AdminImpromptuListPort) = AdminImpromptuList(port)
}

internal data class AdminImpromptuListResponse(
    val items: List<AdminImpromptuListItem>,
    @field:Schema(description = "다음 페이지 커서. 마지막 페이지는 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val nextCursor: String?,
)

internal data class AdminImpromptuListItem(
    val id: Long,
    val title: String,
    val status: ImpromptuRecruitmentStatus,
    val host: AdminImpromptuHostResponse,
    val startsDate: LocalDate,
    @field:Schema(type = "string", example = "18:30", description = "한국 현지 시작 시각(HH:mm). 미정이면 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val startsTime: String?,
    @field:Schema(description = "개설자 1명과 유효한 일반 참여자의 합계")
    val participantCount: Int,
    @field:Schema(description = "개설자를 포함한 정원")
    val capacity: Int,
)

internal data class AdminImpromptuHostResponse(
    val id: Long,
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String?,
    @field:Schema(description = "탈퇴 상태가 아닌 가장 높은 기수 번호", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val generation: Int?,
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val position: Position?,
)

@RestController
@Tag(name = "Admin Impromptu")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminImpromptuListController(private val queries: AdminImpromptuList, private val clock: Clock) {
    @GetMapping("/api/admin/impromptus")
    @Operation(
        summary = "어드민 번개 목록 조회",
        description = "전 기수 번개를 진행 중·지난 번개·숨김 탭으로 조회한다. " +
            "시작 시각부터 지난 번개이며 시각 미정이면 한국 시간 기준 다음 날 00:00부터 지난 번개다. " +
            "날짜·시각·ID 내림차순이며 같은 날짜의 시각 미정 번개는 뒤에 표시한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun list(
        @RequestParam(defaultValue = "ONGOING") tab: AdminImpromptuTab,
        @Parameter(schema = Schema(minimum = "1", maximum = "100"))
        @RequestParam(defaultValue = "20") size: Int,
        @Parameter(description = "같은 탭의 이전 응답 nextCursor", schema = Schema(maxLength = 256))
        @RequestParam(required = false) cursor: String?,
    ): AdminImpromptuListResponse {
        if (size !in 1..100) throw InvalidImpromptuException()
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val previous = cursor?.let { decode(it, tab, now) }
        val asOf = previous?.asOf ?: now
        val page = queries.list(tab, asOf, previous?.key, size)
        return AdminImpromptuListResponse(
            page.items.map { row ->
                AdminImpromptuListItem(
                    row.key.id, row.title,
                    if (row.closed) ImpromptuRecruitmentStatus.CLOSED else ImpromptuRecruitmentStatus.RECRUITING,
                    AdminImpromptuHostResponse(row.host.id, row.host.name, row.host.generation, row.host.position),
                    row.key.date, row.key.time?.format(ADMIN_START_TIME_FORMAT), row.participantCount, row.capacity,
                )
            },
            page.nextKey?.let { key ->
                val payload = "admin-impromptus-v1|$tab|$asOf|${key.date}|${key.time ?: ""}|${key.id}"
                Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray())
            },
        )
    }

    @ExceptionHandler(InvalidImpromptuException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = ResponseEntity.badRequest().body(
        ErrorResponse(ApiErrorCode.INVALID_IMPROMPTU_REQUEST.name, "Invalid tab, size or cursor."),
    )

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun unavailable(e: ImpromptuUnavailableException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse(ApiErrorCode.IMPROMPTU_UNAVAILABLE.name, e.message))

    private fun decode(raw: String, tab: AdminImpromptuTab, now: Instant): AdminImpromptuCursor = try {
        require(raw.length in 1..256)
        val parts = Base64.getUrlDecoder().decode(raw).decodeToString().split('|', limit = 7)
        require(parts.size == 6 && parts[0] == "admin-impromptus-v1" && parts[1] == tab.name)
        val asOf = Instant.parse(parts[2])
        val date = LocalDate.parse(parts[3])
        val time = parts[4].takeIf(String::isNotEmpty)?.let(LocalTime::parse)
        val id = parts[5].toLong()
        require(asOf <= now && asOf >= Instant.EPOCH && date.year in 1..9999 && id > 0)
        AdminImpromptuCursor(asOf, AdminImpromptuKey(date, time, id))
    } catch (_: IllegalArgumentException) {
        throw InvalidImpromptuException()
    } catch (_: DateTimeException) {
        throw InvalidImpromptuException()
    }
}

private data class AdminImpromptuCursor(val asOf: Instant, val key: AdminImpromptuKey)

private val ADMIN_START_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
