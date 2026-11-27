package backend.yappplus.auth

import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserAlreadyWithdrawnException
import backend.yappplus.user.application.UserWithdrawalService
import backend.yappplus.user.application.UserWithdrawalPersistenceException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.CookieValue
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

@RestController
@RequestMapping("/api/users")
@SecurityRequirement(name = "userBearerAuth")
class UserWithdrawalController(
    private val service: UserWithdrawalService,
    private val authProperties: ApiAuthProperties,
) {
    @DeleteMapping("/me")
    @Operation(summary = "계정·동아리 통합 탈퇴", description = "모든 기수 소속과 세션을 폐기하고 구조화된 개인정보를 비식별화한다. Native는 보관한 token을 제거한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "탈퇴 완료", headers = [Header(name = "Set-Cookie", description = "Web refresh cookie가 있으면 만료")]),
            ApiResponse(responseCode = "401", description = "Bearer token이 무효이거나 이미 탈퇴한 계정", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "503", description = "탈퇴 처리 저장소 오류", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    fun withdraw(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(name = "yapp_refresh_token", description = "Web refresh cookie. 실제 이름은 환경 설정에 따른다.", `in` = ParameterIn.COOKIE, required = false)
        @CookieValue(name = "\${yappplus.auth.cookie.name}", required = false) refreshCookie: String?,
        response: HttpServletResponse,
    ): ResponseEntity<Void> {
        service.withdraw(UserId(userId))
        if (refreshCookie != null) {
            val config = authProperties.cookie
            val expired = ResponseCookie.from(config.name, "")
                .httpOnly(true)
                .secure(config.secure)
                .path("/")
                .sameSite(config.sameSite)
                .maxAge(Duration.ZERO)
                .apply { if (config.domain.isNotBlank()) domain(config.domain) }
                .build()
            response.addHeader(HttpHeaders.SET_COOKIE, expired.toString())
        }
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(UserAlreadyWithdrawnException::class)
    fun alreadyWithdrawn(exception: UserAlreadyWithdrawnException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("AUTHENTICATION_FAILED", exception.message))

    @ExceptionHandler(UserWithdrawalPersistenceException::class)
    fun unavailable(exception: UserWithdrawalPersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("USER_WITHDRAWAL_FAILED", exception.message))
}
