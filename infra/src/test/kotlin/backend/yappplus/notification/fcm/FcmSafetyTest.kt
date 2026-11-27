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

    test("dev 전체 수신자 모드는 프로젝트가 일치할 때만 사용자 목록 검사를 생략한다") {
        evaluateDevSendSafety("dev-project", "dev-project", emptySet(), setOf(1, 2), true) shouldBe NotificationSafetyDecision.ALLOWED
        evaluateDevSendSafety("other-project", "dev-project", emptySet(), setOf(1, 2), true) shouldBe NotificationSafetyDecision.BLOCKED
        evaluateDevSendSafety(null, "dev-project", emptySet(), setOf(1), true) shouldBe NotificationSafetyDecision.BLOCKED
        evaluateDevSendSafety("dev-project", "", emptySet(), setOf(1), true) shouldBe NotificationSafetyDecision.BLOCKED
    }

    test("알 수 없는 환경과 prod의 dev 전체 수신자 모드는 비어 있는 대상도 차단한다") {
        NotificationSendSafetyAdapter("local", "", "", "", true).inspectRecipients(emptySet()) shouldBe NotificationSafetyDecision.BLOCKED
        NotificationSendSafetyAdapter("unknown", "", "", "", false).inspectRecipients(emptySet()) shouldBe NotificationSafetyDecision.BLOCKED
        NotificationSendSafetyAdapter("prod", "", "", "", true).inspectRecipients(emptySet()) shouldBe NotificationSafetyDecision.BLOCKED
    }

    test("dev 기본 모드의 허용 목록 누락과 전체 수신자 모드의 목록 중복 설정을 차단한다") {
        NotificationSendSafetyAdapter("dev", "", "firebase-ref", "dev-project", false)
            .inspectRecipients(setOf(1)) shouldBe NotificationSafetyDecision.BLOCKED
        NotificationSendSafetyAdapter("dev", "allowlist-ref", "firebase-ref", "dev-project", true)
            .inspectRecipients(setOf(1)) shouldBe NotificationSafetyDecision.BLOCKED
    }

    test("FCM 송신자는 dev와 prod에서 기대 프로젝트가 일치할 때만 초기화를 허용한다") {
        isApprovedFirebaseProject("dev", "dev-project", "dev-project") shouldBe true
        isApprovedFirebaseProject("prod", "prod-project", "prod-project") shouldBe true
        isApprovedFirebaseProject("prod", "other-project", "prod-project") shouldBe false
        isApprovedFirebaseProject("local", "dev-project", "dev-project") shouldBe false
        isApprovedFirebaseProject("unknown", "dev-project", "dev-project") shouldBe false
        isApprovedFirebaseProject("dev", "dev-project", "") shouldBe false
    }
})
