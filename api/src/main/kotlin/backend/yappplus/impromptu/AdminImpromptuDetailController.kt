package backend.yappplus.impromptu

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.impromptu.application.AdminImpromptuDetailPort
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.impromptu.application.ReadAdminImpromptuDetail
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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Configuration(proxyBeanMethods = false)
internal class AdminImpromptuDetailConfiguration {
    @Bean
    fun readAdminImpromptuDetail(port: AdminImpromptuDetailPort, clock: Clock) = ReadAdminImpromptuDetail(port, clock)
}

internal data class AdminImpromptuDetailHostResponse(
    val id: Long,
    @field:Schema(nullable = true) val name: String?,
    @field:Schema(nullable = true) val position: Position?,
    @field:Schema(nullable = true) val generation: Int?,
)

internal data class AdminImpromptuParticipantResponse(
    @field:Schema(nullable = true) val name: String?,
    val joinedAt: Instant,
    @get:Schema(name = "isHost", requiredMode = Schema.RequiredMode.REQUIRED) val isHost: Boolean,
)

internal data class AdminImpromptuDetailResponse(
    val id: Long,
    val title: String,
    val body: String,
    val status: ImpromptuRecruitmentStatus,
    val participantCount: Int,
    val capacity: Int,
    val host: AdminImpromptuDetailHostResponse,
    val startsDate: LocalDate,
    @field:Schema(nullable = true, example = "18:30") val startsTime: String?,
    @field:Schema(description = "링크가 없으면 빈 문자열") val openChatUrl: String,
    @field:Schema(nullable = true) val adminHiddenAt: Instant?,
    @field:Schema(nullable = true) val adminHiddenReason: String?,
    val hostIneligible: Boolean,
    val participants: List<AdminImpromptuParticipantResponse>,
)

@RestController
@Tag(name = "Admin Impromptu")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminImpromptuDetailController(private val details: ReadAdminImpromptuDetail) {
    @GetMapping("/api/admin/impromptus/{impromptuId}")
    @Operation(summary = "어드민 번개 상세 조회", description = "기수 선택 없이 번개와 현재 참여자 명단을 조회한다. 앱에서 숨긴 번개도 조회할 수 있다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "상세 조회 성공", content = [Content(schema = Schema(implementation = AdminImpromptuDetailResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun detail(@PathVariable @Parameter(schema = Schema(minimum = "1")) impromptuId: Long): AdminImpromptuDetailResponse {
        if (impromptuId <= 0) throw InvalidImpromptuException()
        val detail = details.read(impromptuId)
        val host = detail.host
        return AdminImpromptuDetailResponse(
            detail.id, detail.title, detail.body,
            if (detail.closed) ImpromptuRecruitmentStatus.CLOSED else ImpromptuRecruitmentStatus.RECRUITING,
            detail.participants.size, detail.capacity,
            AdminImpromptuDetailHostResponse(host.id, host.name, host.position, host.generationNumber),
            detail.startsDate, detail.startsTime?.format(TIME_FORMAT), detail.openChatUrl.orEmpty(),
            detail.adminHiddenAt, detail.adminHiddenReason, detail.hostIneligible,
            detail.participants.map { AdminImpromptuParticipantResponse(it.name, it.joinedAt, it.isHost) },
        )
    }

    @ExceptionHandler(InvalidImpromptuException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_IMPROMPTU_REQUEST, "Invalid impromptu ID.")

    @ExceptionHandler(ImpromptuNotFoundException::class)
    fun notFound(e: ImpromptuNotFoundException) = error(HttpStatus.NOT_FOUND, ApiErrorCode.IMPROMPTU_NOT_FOUND, e.message)

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun unavailable(e: ImpromptuUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.IMPROMPTU_UNAVAILABLE, e.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
