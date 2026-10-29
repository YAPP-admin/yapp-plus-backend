package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.NotificationSafetyDecision
import com.google.firebase.messaging.MessagingErrorCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

internal class FcmSafetyTest : FunSpec({
    test("429에 Retry-After가 없어도 최소 60초 뒤 재시도한다") {
        classifyFcmFailure(MessagingErrorCode.QUOTA_EXCEEDED, null).retryAfterSeconds shouldBe 60
        classifyFcmFailure(MessagingErrorCode.QUOTA_EXCEEDED, 120).retryAfterSeconds shouldBe 120
        classifyFcmFailure(MessagingErrorCode.QUOTA_EXCEEDED, 5).retryAfterSeconds shouldBe 60
    }

    test("무효 토큰은 재시도하지 않는다") {
        classifyFcmFailure(MessagingErrorCode.UNREGISTERED, null).result shouldBe PushResult.INVALID_REGISTRATION
    }

    test("dev 허용 목록은 양의 사용자 ID만 허용한다") {
        parseAllowlist("1, 2,1") shouldBe setOf(1L, 2L)
        shouldThrow<IllegalArgumentException> { parseAllowlist("1,abc") }
        shouldThrow<IllegalArgumentException> { parseAllowlist("") }
    }

    test("dev 실제 전송은 프로젝트와 모든 수신자가 일치할 때만 허용한다") {
        evaluateDevSendSafety("dev-project", "dev-project", setOf(1, 2), setOf(1, 2)) shouldBe NotificationSafetyDecision.ALLOWED
        evaluateDevSendSafety("other-project", "dev-project", setOf(1, 2), setOf(1)) shouldBe NotificationSafetyDecision.BLOCKED
        evaluateDevSendSafety("dev-project", "dev-project", setOf(1), setOf(1, 2)) shouldBe NotificationSafetyDecision.BLOCKED
    }
})
