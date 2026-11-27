package backend.yappplus.staff

import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.web.filter.OncePerRequestFilter

const val STAFF_ID_ATTRIBUTE = "yappplus.staff.id"
internal const val STAFF_ACCESS_TOKEN_ATTRIBUTE = "yappplus.staff.accessToken"

class StaffAuthenticationFilter(
    private val authenticationPort: StaffAccessTokenAuthenticationPort,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val path = request.requestPath()
        val isAdminPath = path == ADMIN_ROOT || path.startsWith("$ADMIN_ROOT/")
        val isPublicLogin = path == LOGIN_PATH && request.method == HttpMethod.POST.name()
        return !isAdminPath || request.method == HttpMethod.OPTIONS.name() || isPublicLogin
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val token = request.bearerToken()
        val staffId = token?.let(authenticationPort::authenticate)
        if (staffId == null) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            response.contentType = "application/json"
            response.characterEncoding = Charsets.UTF_8.name()
            response.writer.write(
                "{\"code\":\"STAFF_AUTHENTICATION_FAILED\",\"message\":\"Staff access token is invalid.\"}",
            )
            return
        }

        request.setAttribute(STAFF_ID_ATTRIBUTE, staffId.value)
        request.setAttribute(STAFF_ACCESS_TOKEN_ATTRIBUTE, token)
        filterChain.doFilter(request, response)
    }

    private companion object {
        const val ADMIN_ROOT = "/api/admin"
        const val LOGIN_PATH = "/api/admin/auth/sessions"
    }
}

private fun HttpServletRequest.bearerToken(): String? =
    getHeader(HttpHeaders.AUTHORIZATION)
        ?.takeIf { it.startsWith("Bearer ") }
        ?.removePrefix("Bearer ")
        ?.trim()
        ?.takeIf(String::isNotBlank)

private fun HttpServletRequest.requestPath(): String = requestURI.removePrefix(contextPath)
