package backend.yappplus.member

import backend.yappplus.member.application.StaffAccessPort
import backend.yappplus.member.application.StaffAuthorization
import backend.yappplus.user.GenerationAuthorizationRequest
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.HandlerInterceptor
import java.time.Clock

internal const val STAFF_USER_ID_ATTRIBUTE = "yappplus.staff.userId"

class StaffAuthenticationInterceptor(
    private val staffAccessPort: StaffAccessPort,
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
            request.requestURI.startsWith("/api/staff/") ->
                return writeError(response, 403, "STAFF_REQUIRED", "Authorization declaration is required.")
            else -> return true
        }
        val authorization = request.getHeader("Authorization")
        val token = authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
        if (token.isNullOrBlank()) return writeError(response, 401, "AUTHENTICATION_FAILED", "Staff authentication is required.")
        return when (val result = staffAccessPort.authorize(
            token,
            clock.instant(),
            requestAuthorization,
        )) {
            is StaffAuthorization.Authorized -> {
                request.setAttribute(STAFF_USER_ID_ATTRIBUTE, result.userId)
                true
            }
            StaffAuthorization.Unauthorized -> writeError(response, 401, "AUTHENTICATION_FAILED", "Access token is invalid or expired.")
            StaffAuthorization.Forbidden -> writeError(response, 403, "STAFF_REQUIRED", "Generation staff authority is required.")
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
