package backend.yappplus.impromptu

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.impromptu.application.AdminImpromptuVisibility
import backend.yappplus.impromptu.application.AdminImpromptuVisibilityPort
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.impromptu.application.InvalidImpromptuHideReasonException
import com.fasterxml.jackson.annotation.JsonCreator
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
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.databind.JsonNode

@Configuration(proxyBeanMethods = false)
internal class AdminImpromptuVisibilityConfiguration {
    @Bean
    fun adminImpromptuVisibility(port: AdminImpromptuVisibilityPort) = AdminImpromptuVisibility(port)
}

internal data class HideImpromptuRequest(
    @field:Schema(description = "프리셋 또는 직접 입력한 숨김 사유. 앞뒤 공백 제거 후 1~300자", example = "홍보·광고성 내용", requiredMode = Schema.RequiredMode.REQUIRED)
    val reason: String,
) {
    companion object {
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun fromJson(body: JsonNode): HideImpromptuRequest {
            val reason = body.path("reason")
            require(reason.isString) { "Hide reason must be a string." }
            return HideImpromptuRequest(reason.stringValue())
        }
    }
}

@RestController
@Tag(name = "Admin Impromptu")
@SecurityRequirement(name = "staffBearerAuth")
@ApiResponses(
    ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
)
internal class AdminImpromptuVisibilityController(private val visibility: AdminImpromptuVisibility) {
    @PutMapping("/api/admin/impromptus/{impromptuId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "번개 숨김", description = "앱에서 번개를 숨기고 사유를 저장한다. 재요청은 최초 숨김 기록을 보존한다.")
    @ApiResponse(responseCode = "204", description = "숨김 완료")
    fun hide(
        @PathVariable @Parameter(schema = Schema(minimum = "1")) impromptuId: Long,
        @RequestBody request: HideImpromptuRequest,
    ) = visibility.hide(requirePositiveId(impromptuId), request.reason)

    @DeleteMapping("/api/admin/impromptus/{impromptuId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "번개 숨김 해제", description = "어드민 숨김 시각과 사유를 지운다. 앱의 다른 공개 조건은 계속 적용된다.")
    @ApiResponse(responseCode = "204", description = "숨김 해제 완료")
    fun unhide(@PathVariable @Parameter(schema = Schema(minimum = "1")) impromptuId: Long) =
        visibility.unhide(requirePositiveId(impromptuId))

    private fun requirePositiveId(id: Long) = id.takeIf { it > 0 } ?: throw InvalidImpromptuException()

    @ExceptionHandler(InvalidImpromptuException::class, InvalidImpromptuHideReasonException::class, HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_IMPROMPTU_REQUEST, "Invalid impromptu ID or hide reason.")

    @ExceptionHandler(ImpromptuNotFoundException::class)
    fun notFound(e: ImpromptuNotFoundException) = error(HttpStatus.NOT_FOUND, ApiErrorCode.IMPROMPTU_NOT_FOUND, e.message)

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun unavailable(e: ImpromptuUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.IMPROMPTU_UNAVAILABLE, e.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}
