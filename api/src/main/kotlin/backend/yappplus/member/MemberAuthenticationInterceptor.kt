package backend.yappplus.member

import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.AdminAuthorization
import backend.yappplus.user.GenerationAuthorizationRequest
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.HandlerInterceptor
import java.time.Clock

internal const val ADMIN_USER_ID_ATTRIBUTE = "yappplus.admin.userId"

class MemberAuthenticationInterceptor(
    private val adminAccessPort: AdminAccessPort,
    private val clock: Clock = Clock.systemUTC(),
) : HandlerInterceptor {
    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (handler !is HandlerMethod) return true
        val generationAnnotation = handler.getMethodAnnotation(RequiresGenerationAuthority::class.java)
            ?: handler.beanType.getAnnotation(RequiresGenerationAuthority::class.java)
        val globalAnnotation = handler.getMethodAnnotation(RequiresGlobalAuthority::class.java)
            ?: handler.beanType.getAnnotation(RequiresGlobalAuthority::class.java)
        if (generationAnnotation != null && globalAnnotation != null) {
            return writeError(response, 500, "INVALID_AUTHORIZATION_DECLARATION", "Conflicting authorization annotations.")
        }
        val requestAuthorization = when {
            generationAnnotation != null -> {
                val variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)
                    as? Map<*, *> ?: return writeError(response, 403, "STAFF_REQUIRED", "Target generation is required.")
                val generationId = variables[generationAnnotation.targetGenerationVariable]
                    ?.toString()?.toLongOrNull()?.takeIf { it > 0 }
                    ?: return writeError(response, 403, "STAFF_REQUIRED", "Target generation is invalid.")
                GenerationAuthorizationRequest(generationId, generationAnnotation.authority)
            }
            globalAnnotation != null -> GenerationAuthorizationRequest(null, globalAnnotation.authority)
            request.requestURI.startsWith("/api/admin/") ->
                return writeError(response, 403, "STAFF_REQUIRED", "Authorization declaration is required.")
            else -> return true
        }
        val authorization = request.getHeader("Authorization")
        val token = authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
        if (token.isNullOrBlank()) return writeError(response, 401, "AUTHENTICATION_FAILED", "Admin authentication is required.")
        return when (val result = adminAccessPort.authorize(
            token,
            clock.instant(),
            requestAuthorization,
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
