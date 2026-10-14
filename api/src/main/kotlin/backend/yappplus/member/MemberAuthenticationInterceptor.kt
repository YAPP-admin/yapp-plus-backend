package backend.yappplus.member

import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.AdminAuthorization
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
        return when (val result = adminAccessPort.authorize(token, clock.instant())) {
            is AdminAuthorization.Authorized -> {
                request.setAttribute(ADMIN_USER_ID_ATTRIBUTE, result.userId)
                true
            }
            AdminAuthorization.Unauthorized -> writeError(response, 401, "AUTHENTICATION_FAILED", "Access token is invalid or expired.")
            AdminAuthorization.Forbidden -> writeError(response, 403, "ADMIN_REQUIRED", "ADMIN role is required.")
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
