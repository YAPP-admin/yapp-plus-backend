package backend.yappplus.notification

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class NotificationTest : FunSpec({
    test("Unicode 코드포인트 120개까지 알림 내용을 허용한다") {
        NotificationContent("😀".repeat(120)).value shouldBe "😀".repeat(120)
        shouldThrow<IllegalArgumentException> { NotificationContent("😀".repeat(121)) }
        shouldThrow<IllegalArgumentException> { NotificationContent("  ") }
    }

    test("과거 예약 시각을 거부하고 즉시 요청은 대기 상태로 만든다") {
        val now = Instant.parse("2026-10-30T00:00:00Z")
        val audience = NotificationAudience(NotificationTargetRole.ALL_USERS)
        NotificationDraft(NotificationContent("알림"), audience, null, now).initialStatus shouldBe NotificationStatus.QUEUED
        shouldThrow<IllegalArgumentException> {
            NotificationDraft(NotificationContent("알림"), audience, now, now)
        }
    }

    test("대상자와 기기 부재 및 일부 실패를 서로 다른 상태로 분류한다") {
        NotificationOutcome.determine(0, 0, 0, 0, 0) shouldBe NotificationStatus.NO_RECIPIENTS
        NotificationOutcome.determine(1, 0, 0, 0, 0) shouldBe NotificationStatus.NO_DEVICES
        NotificationOutcome.determine(1, 2, 1, 1, 0) shouldBe NotificationStatus.PARTIALLY_FAILED
        NotificationOutcome.determine(1, 2, 1, 0, 1) shouldBe NotificationStatus.RETRY_PENDING
    }
})
