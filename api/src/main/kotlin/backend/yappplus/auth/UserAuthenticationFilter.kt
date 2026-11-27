package backend.yappplus.auth

import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalRequiredException
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock

internal const val AUTHENTICATED_USER_ID_ATTRIBUTE = "yappplus.user.id"
internal const val AUTHENTICATED_SESSION_ID_ATTRIBUTE = "yappplus.user.session.id"

class UserAuthenticationFilter(
    private val authenticationPort: AccessTokenAuthenticationPort,
    private val clock: Clock,
    private val approval: MemberApprovalAccessService,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !UserApiAccessPolicy.requiresUserAuthentication(request.method, request.requestPath())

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
        val identity = if (NOTIFICATION_DEVICE_PATH.matches(request.requestPath())) {
            token?.let { authenticationPort.authenticateSession(it, clock.instant()) }
        } else null
        val userId = identity?.userId ?: token?.takeUnless { NOTIFICATION_DEVICE_PATH.matches(request.requestPath()) }
            ?.let { authenticationPort.authenticate(it, clock.instant()) }
        if (userId == null) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            response.contentType = "application/json"
            response.characterEncoding = Charsets.UTF_8.name()
            response.writer.write(
                "{\"code\":\"AUTHENTICATION_FAILED\",\"message\":\"Access token is invalid or expired.\"}",
            )
            return
        }
        if (UserApiAccessPolicy.requiresApproval(request.method, request.requestPath())) {
            try {
                if (UserApiAccessPolicy.permitsPendingDevice(request.method, request.requestPath())) {
                    approval.requireApprovedOrPendingForDevice(userId)
                } else approval.requireApproved(userId)
            } catch (_: MemberApprovalRequiredException) {
                writeApprovalError(response, 403, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, "Member approval is required.")
                return
            } catch (_: MemberApprovalCheckUnavailableException) {
                writeApprovalError(response, 503, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, "Member approval could not be checked.")
                return
            }
        }
        request.setAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE, userId.value)
        identity?.let { request.setAttribute(AUTHENTICATED_SESSION_ID_ATTRIBUTE, it.sessionId) }
        filterChain.doFilter(request, response)
    }

    private fun writeApprovalError(response: HttpServletResponse, status: Int, code: ApiErrorCode, message: String) {
        response.status = status
        response.contentType = "application/json"
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write("{\"code\":\"${code.name}\",\"message\":\"$message\"}")
    }

    private companion object {
        val NOTIFICATION_DEVICE_PATH = Regex("^/api/users/me/notification-devices/[^/]+$")

    }
}

private fun HttpServletRequest.requestPath(): String = requestURI.removePrefix(contextPath)
