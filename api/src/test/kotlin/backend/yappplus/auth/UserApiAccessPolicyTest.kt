package backend.yappplus.auth

import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Clock

class UserApiAccessPolicyTest : FunSpec({
    test("PENDING 기기 예외는 정확한 PUT·DELETE 경로만 분류하고 승인 검사는 계속 요구한다") {
        listOf("PUT", "DELETE").forEach { method ->
            UserApiAccessPolicy.permitsPendingDevice(method, "/api/users/me/notification-devices/fid") shouldBe true
            UserApiAccessPolicy.requiresApproval(method, "/api/users/me/notification-devices/fid") shouldBe true
        }
        listOf("GET", "HEAD", "POST", "PATCH").forEach { UserApiAccessPolicy.permitsPendingDevice(it, "/api/users/me/notification-devices/fid") shouldBe false }
        listOf("/api/users/me/notification-devices", "/api/users/me/notification-devices/", "/api/users/me/notification-devices/fid/extra").forEach {
            UserApiAccessPolicy.permitsPendingDevice("PUT", it) shouldBe false
        }
    }
    test("GET과 HEAD 예외만 승인 검사에서 제외하고 변경 요청은 검사한다") {
        listOf("/api/users/me", "/api/sessions/current-week", "/api/generations/current/sessions", "/api/posts", "/api/posts/1", "/api/posts/{postId}").forEach { path ->
            listOf("GET", "HEAD").forEach { method ->
                UserApiAccessPolicy.requiresUserAuthentication(method, path) shouldBe true
                UserApiAccessPolicy.requiresApproval(method, path) shouldBe false
            }
            UserApiAccessPolicy.requiresApproval("PATCH", path) shouldBe true
        }
        UserApiAccessPolicy.requiresApproval("DELETE", "/api/users/me") shouldBe false
    }
    test("알려지지 않은 앱 경로와 비슷한 인증 경로도 기본 인증과 승인을 요구한다") {
        listOf("/api/future-feature", "/api/posts/1/read", "/api/posts/1/private", "/api/auth/unknown", "/api/users/me/extra", "/api/admin-looking").forEach { path ->
            UserApiAccessPolicy.requiresApproval("GET", path) shouldBe true
            UserApiAccessPolicy.requiresApproval("POST", path) shouldBe true
        }
        UserApiAccessPolicy.requiresApproval("POST", "/api/auth/oidc/apple/notifications/extra") shouldBe true
        UserApiAccessPolicy.requiresUserAuthentication("GET", "/api/admin/generations") shouldBe false
        UserApiAccessPolicy.requiresUserAuthentication("POST", "/api/auth/oidc/apple/notifications") shouldBe false
        UserApiAccessPolicy.requiresUserAuthentication("OPTIONS", "/api/unknown") shouldBe false
    }
    test("승인 조회 실패는 503이고 미승인 403과 구분하며 업무 체인을 호출하지 않는다") {
        listOf(false, true).forEach { failure ->
            val filter = UserAuthenticationFilter(AccessTokenAuthenticationPort { _, _ -> UserId(1) }, Clock.systemUTC(),
                MemberApprovalAccessService { if (failure) throw MemberApprovalCheckUnavailableException() else MemberReviewStatus.PENDING })
            val request = MockHttpServletRequest("GET", "/api/users/me/notifications").apply { addHeader("Authorization", "Bearer valid") }
            val response = MockHttpServletResponse()
            var called = false
            filter.doFilter(request, response) { _, _ -> called = true }
            response.status shouldBe if (failure) 503 else 403
            response.contentAsString.contains(if (failure) "MEMBER_APPROVAL_CHECK_UNAVAILABLE" else "MEMBER_APPROVAL_REQUIRED") shouldBe true
            called shouldBe false
        }
    }
    test("미인증 요청은 승인 저장소를 호출하지 않고 401을 반환한다") {
        var queried = false
        val filter = UserAuthenticationFilter(AccessTokenAuthenticationPort { _, _ -> null }, Clock.systemUTC(),
            MemberApprovalAccessService { queried = true; MemberReviewStatus.APPROVED })
        val response = MockHttpServletResponse()
        filter.doFilter(MockHttpServletRequest("GET", "/api/unknown"), response) { _, _ -> error("체인 호출 금지") }
        response.status shouldBe 401
        queried shouldBe false
    }
})
