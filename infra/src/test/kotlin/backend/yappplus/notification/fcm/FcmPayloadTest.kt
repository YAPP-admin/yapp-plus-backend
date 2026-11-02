package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushMessage
import backend.yappplus.post.application.PostPushMessage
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
