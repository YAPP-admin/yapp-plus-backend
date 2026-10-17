package backend.yappplus.member

import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.AdminAuthorization
import backend.yappplus.user.GenerationAuthorizationRequest
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.servlet.HandlerInterceptor
import java.time.Clock

internal const val ADMIN_USER_ID_ATTRIBUTE = "yappplus.admin.userId"

class MemberAuthenticationInterceptor(
    private val adminAccessPort: AdminAccessPort,
    private val clock: Clock = Clock.systemUTC(),
) : HandlerInterceptor {
    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (!request.requestURI.startsWith("/api/admin/")) return true
        val authorization = request.getHeader("Authorization")
        val token = authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
        if (token.isNullOrBlank()) return writeError(response, 401, "AUTHENTICATION_FAILED", "Admin authentication is required.")
        val generationId = Regex("/(?:cohorts|generations)/(\\d+)(?:/|$)")
            .find(request.requestURI)?.groupValues?.get(1)?.toLongOrNull()
        val sensitive = request.requestURI.contains("membership") ||
            request.requestURI.contains("roster") ||
            request.requestURI.contains("recipient")
        val requiredAuthority = backend.yappplus.user.GenerationAuthorityCode.STAFF_MANAGE
            .takeIf { request.requestURI.contains("/staff") }
        return when (val result = adminAccessPort.authorize(
            token,
            clock.instant(),
            GenerationAuthorizationRequest(generationId, request.method, sensitive, requiredAuthority),
        )) {
            is AdminAuthorization.Authorized -> {
                request.setAttribute(ADMIN_USER_ID_ATTRIBUTE, result.userId)
                true
            }
            AdminAuthorization.Unauthorized -> writeError(response, 401, "AUTHENTICATION_FAILED", "Access token is invalid or expired.")
            AdminAuthorization.Forbidden -> writeError(response, 403, "STAFF_REQUIRED", "Generation staff authority is required.")
        }
    }

    private fun writeError(response: HttpServletResponse, status: Int, code: String, message: String): Boolean {
        response.status = status
        response.contentType = "application/json"
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write("{\"code\":\"$code\",\"message\":\"$message\"}")
        return false
    }
}
