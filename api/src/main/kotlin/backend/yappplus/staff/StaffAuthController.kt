package backend.yappplus.staff

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.application.StaffAuthenticationFailedException
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class StaffLoginRequest(
    @field:Schema(example = "staff-login-id")
    val loginId: String,
    @field:Schema(example = "staff-password", format = "password")
    val password: String,
)

data class StaffSummaryResponse(
    val id: Long,
    val displayName: String,
)

data class StaffLoginResponse(
    val staff: StaffSummaryResponse,
    val accessToken: String,
)

@RestController
@RequestMapping("/api/admin/auth/sessions")
@Tag(name = "Staff Authentication", description = "독립 Staff 계정 로그인과 현재 세션 관리")
class StaffAuthController(
    private val service: StaffAuthenticationService,
) {
    @PostMapping
    @Operation(summary = "Staff 로그인", description = "DBA가 발급한 로그인 아이디와 비밀번호로 Staff 전용 access token을 발급한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "로그인 성공"),
            ApiResponse(
                responseCode = "401",
                description = "STAFF_AUTHENTICATION_FAILED",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    fun login(@RequestBody request: StaffLoginRequest): StaffLoginResponse {
        val result = service.login(StaffLoginCommand(request.loginId, request.password))
        val staffId = requireNotNull(result.staff.id)
        return StaffLoginResponse(
            staff = StaffSummaryResponse(staffId.value, result.staff.displayName),
            accessToken = result.accessToken,
        )
    }

    @DeleteMapping("/current")
    @SecurityRequirement(name = "staffBearerAuth")
    @Operation(summary = "현재 Staff 세션 로그아웃")
    @ApiResponse(responseCode = "204", description = "현재 Staff 세션 폐기")
    fun logout(
        @RequestAttribute(STAFF_ACCESS_TOKEN_ATTRIBUTE) accessToken: String,
    ): ResponseEntity<Void> {
        service.logout(accessToken)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(StaffAuthenticationFailedException::class)
    fun unauthorized(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .body(ErrorResponse("STAFF_AUTHENTICATION_FAILED", "Staff login id or password is invalid."))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalidRequest(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_STAFF_AUTHENTICATION_REQUEST", exception.message))
}
