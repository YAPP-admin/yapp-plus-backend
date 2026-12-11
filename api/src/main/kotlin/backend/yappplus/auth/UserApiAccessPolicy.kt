package backend.yappplus.auth

/** Runtime requests and OpenAPI templates share the same deny-by-default app policy. */
object UserApiAccessPolicy {
    fun requiresUserAuthentication(method: String, path: String): Boolean =
        method != "OPTIONS" && path.startsWith("/api/") &&
            path != "/api/admin" && !path.startsWith("/api/admin/") &&
            !PUBLIC_AUTH.any { (verb, endpoint) -> verb == (if (method == "HEAD") "GET" else method) && endpoint == path }

    fun requiresApproval(method: String, path: String): Boolean =
        requiresUserAuthentication(method, path) && !isApprovalException(method, path)

    fun permitsPendingDevice(method: String, path: String): Boolean =
        method in setOf("PUT", "DELETE") && Regex("^/api/users/me/notification-devices/[^/]+$").matches(path)

    private fun isApprovalException(method: String, path: String): Boolean =
        (path == "/api/users/me" && method == "DELETE") ||
            (method in setOf("GET", "HEAD") &&
                (path in READ_EXCEPTIONS || POST_DETAIL.matches(path)))

    private val READ_EXCEPTIONS = setOf("/api/users/me", "/api/sessions/current-week",
        "/api/generations/current/sessions", "/api/posts")
    private val POST_DETAIL = Regex("^/api/posts/(?:[0-9]+|\\{postId\\})$")
    private val PUBLIC_AUTH = setOf(
        "GET" to "/api/app-versions/minimum",
        "POST" to "/api/users",
        "POST" to "/api/auth/oidc/kakao/native-authentications",
        "POST" to "/api/auth/oidc/google/native-authentications",
        "POST" to "/api/auth/oidc/apple/native-authentications",
        "GET" to "/api/auth/oidc/kakao/authorization-requests",
        "GET" to "/api/auth/oidc/google/authorization-requests",
        "GET" to "/api/auth/oidc/apple/authorization-requests",
        "GET" to "/api/auth/oidc/kakao/callback",
        "GET" to "/api/auth/oidc/google/callback",
        "POST" to "/api/auth/oidc/apple/callback",
        "POST" to "/api/auth/oidc/apple/notifications",
        "POST" to "/api/auth/oidc/mobile-handoffs",
        "POST" to "/api/auth/session-renewals",
        "DELETE" to "/api/auth/sessions/current",
    )
}
