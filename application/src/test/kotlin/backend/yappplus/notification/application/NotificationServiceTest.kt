package backend.yappplus.notification.application

import backend.yappplus.notification.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class NotificationServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-30T00:00:00Z")
    val port = object : NotificationPort {
        var created: NotificationDraft? = null
        var registered = false
        override fun create(staffId: Long, idempotencyKey: String, draft: NotificationDraft): CreatedNotification {
            created = draft
            return CreatedNotification(42, draft.initialStatus, draft.scheduledAt)
        }
        override fun cancel(id: Long, now: Instant) = CancelResult.CANCELED
        override fun registerDevice(command: DeviceRegistrationCommand, now: Instant) { registered = true }
        override fun removeDevice(userId: Long, sessionId: UUID, installationId: String) = Unit
        override fun dispatchDue(now: Instant, limit: Int, sender: PushSenderPort) = DispatchSummary(0, 0)
    }
    val service = NotificationService(port, PushSenderPort { PushResult.ACCEPTED }, Clock.fixed(now, ZoneOffset.UTC))

    given("예약 발송 요청이 들어오면") {
        `when`("미래 시각과 대상이 유효하면") {
            then("예약 상태로 저장한다") {
                service.create(CreateNotificationCommand(1, "key", "공지", NotificationAudience(NotificationTargetRole.PLAYER), now.plusSeconds(60))).status shouldBe NotificationStatus.SCHEDULED
                port.created?.scheduledAt shouldBe now.plusSeconds(60)
            }
        }
        `when`("키가 비어 있으면") {
            then("영속화 전에 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    service.create(CreateNotificationCommand(1, "", "공지", NotificationAudience(NotificationTargetRole.PLAYER), null))
                }
            }
        }
    }

    given("기기 등록 요청이 들어오면") {
        `when`("FID와 토큰이 유효하면") {
            then("현재 세션 등록을 전달한다") {
                service.register(DeviceRegistrationCommand(1, UUID.randomUUID(), "fid_1", DevicePlatform.ANDROID, "token"))
                port.registered shouldBe true
            }
        }
        `when`("FCM 토큰에 제어 문자가 있으면") {
            then("영속화 전에 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    service.register(DeviceRegistrationCommand(1, UUID.randomUUID(), "fid_1", DevicePlatform.ANDROID, "token\u0000value"))
                }
            }
        }
    }
})
