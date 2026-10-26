package backend.yappplus.auth

import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock

internal const val AUTHENTICATED_USER_ID_ATTRIBUTE = "yappplus.user.id"

class UserAuthenticationFilter(
    private val authenticationPort: AccessTokenAuthenticationPort,
    private val clock: Clock,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        (request.requestPath() !in USER_SESSION_PATHS &&
            !request.requestPath().startsWith("/api/posts/") &&
            request.requestPath() != "/api/users/me" &&
            !TEAM_PHOTO_PATH.matches(request.requestPath())) ||
            request.method == HttpMethod.OPTIONS.name() ||
            request.method !in authenticatedMethods(request.requestPath())

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val token = request.getHeader(HttpHeaders.AUTHORIZATION)
            ?.takeIf { it.startsWith("Bearer ") }
            ?.removePrefix("Bearer ")
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val userId = token?.let { authenticationPort.authenticate(it, clock.instant()) }
        if (userId == null) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            response.contentType = "application/json"
            response.characterEncoding = Charsets.UTF_8.name()
            response.writer.write(
                "{\"code\":\"AUTHENTICATION_FAILED\",\"message\":\"Access token is invalid or expired.\"}",
            )
            return
        }
        request.setAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE, userId.value)
        filterChain.doFilter(request, response)
    }

    private companion object {
        val USER_SESSION_PATHS = setOf(
            "/api/sessions/current-week",
            "/api/generations/current/sessions",
            "/api/attendance-reports",
            "/api/attendance-verifications",
            "/api/attendance-history",
            "/api/attendance-scores/me",
            "/api/posts",
        )
        val READ_METHODS = setOf(HttpMethod.GET.name(), HttpMethod.HEAD.name())
        val TEAM_PHOTO_PATH = Regex("^/api/sessions/[0-9]+/team-attendance-photos(?:/presign)?$")
        val POST_READ_PATH = Regex("^/api/posts/[^/]+/read$")

        fun authenticatedMethods(path: String): Set<String> =
            when {
                path == "/api/attendance-reports" || path == "/api/attendance-verifications" || TEAM_PHOTO_PATH.matches(path) -> READ_METHODS + HttpMethod.POST.name()
                path == "/api/users/me" -> setOf(HttpMethod.DELETE.name())
                POST_READ_PATH.matches(path) -> READ_METHODS + HttpMethod.PUT.name()
                else -> READ_METHODS
            }
    }
}

private fun HttpServletRequest.requestPath(): String = requestURI.removePrefix(contextPath)
