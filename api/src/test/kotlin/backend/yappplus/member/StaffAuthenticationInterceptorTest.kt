package backend.yappplus.member

import backend.yappplus.member.application.StaffAccessPort
import backend.yappplus.member.application.StaffAuthorization
import backend.yappplus.user.GenerationAuthorizationRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.method.HandlerMethod
import java.time.Instant

internal class StaffAuthenticationInterceptorTest : FunSpec({
    val interceptor = StaffAuthenticationInterceptor(UnusedStaffAccessPort())
    val handler = HandlerMethod(
        UnannotatedController(),
        UnannotatedController::class.java.getDeclaredMethod("handle"),
    )

    test("annotation 없는 admin API 요청은 fail-closed로 거부한다") {
        val request = MockHttpServletRequest("GET", "/api/admin/unannotated")
        val response = MockHttpServletResponse()

        interceptor.preHandle(request, response, handler) shouldBe false
        response.status shouldBe 403
        response.contentAsString.contains("Authorization declaration is required.") shouldBe true
    }

    test("일반 사용자 API는 백오피스 fail-closed 경계에 포함하지 않는다") {
        val request = MockHttpServletRequest("GET", "/api/users/unannotated")
        val response = MockHttpServletResponse()

        interceptor.preHandle(request, response, handler) shouldBe true
    }
})

private class UnannotatedController {
    fun handle() = Unit
}

private class UnusedStaffAccessPort : StaffAccessPort {
    override fun authorize(
        accessToken: String,
        now: Instant,
        request: GenerationAuthorizationRequest,
    ): StaffAuthorization = error("annotation 없는 요청에서는 호출되지 않아야 한다")
}
