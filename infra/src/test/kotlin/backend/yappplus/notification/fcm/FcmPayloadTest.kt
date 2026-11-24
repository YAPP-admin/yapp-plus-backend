package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushMessage
import backend.yappplus.post.application.PostPushMessage
import backend.yappplus.notification.SessionReminderKind
import java.time.Instant
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FcmPayloadTest : FunSpec({
    test("공지 푸시는 최초 제목과 공지 상세 식별자만 담는다") {
        val payload = buildPostMessage(PostPushMessage(42, 93, "공지 제목", "fcm-token"))
        payload.field("notification")!!.field("title") shouldBe "공지 제목"
        payload.field("notification")!!.field("body") shouldBe null
        payload.field("data") shouldBe mapOf("source" to "POST", "postId" to "42", "postPushDeliveryId" to "93")
        payload.field("token") shouldBe "fcm-token"
    }

    test("세션 알림은 일정 이동 정보와 Android 및 APNs 만료를 포함한다") {
        val now = Instant.parse("2026-11-21T05:10:00Z")
        val expiry = now.plusSeconds(600)
        val payload = buildNotificationMessage(PushMessage(13, "세션 내용", "fcm-token", 42,
            SessionReminderKind.AFTER_REGULAR_START, expiry), now)
        payload.field("data") shouldBe mapOf("notificationId" to "13", "source" to "SESSION_REMINDER",
            "sessionId" to "42", "reminderKind" to "AFTER_REGULAR_START", "navigationTarget" to "SESSION_SCHEDULE")
        payload.field("androidConfig")!!.field("ttl") shouldBe "600s"
        payload.field("apnsConfig")!!.field("headers") shouldBe mapOf("apns-expiration" to expiry.epochSecond.toString())
        shouldThrow<IllegalArgumentException> {
            buildNotificationMessage(PushMessage(13, "만료", "fcm-token", 42, SessionReminderKind.AFTER_REGULAR_START, now), now)
        }
    }

    test("정산푸시는제목과정산상세이동식별자를제공하고본문한도를검사한다") {
        val payload=buildNotificationMessage(PushMessage(13,"정산 본문","token",title="정산 제목",settlementId=7,afterpartyId=8,settlementKind="CREATED"))
        payload.field("notification")!!.field("title") shouldBe "정산 제목"
        payload.field("data") shouldBe mapOf("notificationId" to "13","source" to "SETTLEMENT","settlementId" to "7","afterpartyId" to "8","settlementKind" to "CREATED","navigationTarget" to "SETTLEMENT")
        shouldThrow<IllegalArgumentException>{buildNotificationMessage(PushMessage(13,"가".repeat(257),"token",title="제목",settlementId=7,afterpartyId=8,settlementKind="CREATED"))}
    }

    test("일반 알림은 기존 본문과 notificationId 형식을 유지한다") {
        val payload = buildNotificationMessage(PushMessage(13, "알림 본문", "fcm-token"))
        payload.field("notification")!!.field("title") shouldBe null
        payload.field("notification")!!.field("body") shouldBe "알림 본문"
        payload.field("data") shouldBe mapOf("notificationId" to "13")
        payload.field("token") shouldBe "fcm-token"
    }
})

private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).let {
    it.isAccessible = true
    it.get(this)
}
