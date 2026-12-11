package backend.yappplus.appversion

import backend.yappplus.appversion.application.AppVersionPolicyUnavailableException
import backend.yappplus.appversion.application.MinimumBuildVersionPort
import backend.yappplus.appversion.application.MinimumBuildVersionQuery
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class MinimumBuildVersionResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["android", "ios"])
    val platform: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0", description = "최소 지원 빌드 번호. 0은 비활성.")
    val minimumBuildVersion: Long,
)

@Configuration(proxyBeanMethods = false)
class AppVersionPolicyConfiguration {
    @Bean
    fun minimumBuildVersionQuery(port: MinimumBuildVersionPort) = MinimumBuildVersionQuery(port)
}

@RestController
class AppVersionPolicyController(private val query: MinimumBuildVersionQuery) {
    @Operation(
        summary = "플랫폼별 최소 지원 앱 빌드 조회",
        description = "로그인 전에 조회한다. 설치 빌드가 최소 지원 빌드보다 낮을 때 앱에서 업데이트를 요구한다.",
        responses = [
            ApiResponse(responseCode = "200", description = "조회 성공",
                headers = [Header(name = HttpHeaders.CACHE_CONTROL, description = "no-store")],
                content = [Content(schema = Schema(implementation = MinimumBuildVersionResponse::class))]),
            ApiResponse(responseCode = "400", description = "INVALID_APP_PLATFORM",
                headers = [Header(name = HttpHeaders.CACHE_CONTROL, description = "no-store")],
                content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
            ApiResponse(responseCode = "503", description = "APP_VERSION_POLICY_UNAVAILABLE",
                headers = [Header(name = HttpHeaders.CACHE_CONTROL, description = "no-store")],
                content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ],
    )
    @GetMapping("/api/app-versions/minimum")
    fun minimum(
        @Parameter(required = true, schema = Schema(allowableValues = ["android", "ios"]))
        @RequestParam(required = false) platform: String?,
    ): ResponseEntity<*> {
        val resolved = AppPlatform.entries.firstOrNull { it.key == platform }
            ?: return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ErrorResponse(ApiErrorCode.INVALID_APP_PLATFORM.name, "Platform must be android or ios."))
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(MinimumBuildVersionResponse(resolved.key, query.get(resolved)))
    }

    @ExceptionHandler(AppVersionPolicyUnavailableException::class)
    fun unavailable(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .cacheControl(CacheControl.noStore())
        .body(ErrorResponse(ApiErrorCode.APP_VERSION_POLICY_UNAVAILABLE.name, "App version policy is unavailable."))
}
