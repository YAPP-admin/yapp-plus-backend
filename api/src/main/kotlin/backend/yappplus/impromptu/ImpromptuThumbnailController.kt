package backend.yappplus.impromptu

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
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

internal data class ImpromptuThumbnailLinkResponse(val url: String, val expiresAt: Instant)

@RestController
@SecurityRequirement(name = "userBearerAuth")
internal class ImpromptuThumbnailController(private val queries: ImpromptuQueries) {
    @GetMapping("/api/impromptus/{id}/thumbnail-image")
    @Operation(summary = "번개 대표 사진 조회 URL 재발급", description = "미래 날짜의 공개 번개에 최대 5분 유효한 읽기 URL을 발급한다.")
    @ApiResponse(
        responseCode = "200",
        description = "대표 사진 URL",
        content = [Content(schema = Schema(implementation = ImpromptuThumbnailLinkResponse::class))],
        headers = [Header(name = "Cache-Control", schema = Schema(type = "string", example = "no-store"))],
    )
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE / MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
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
