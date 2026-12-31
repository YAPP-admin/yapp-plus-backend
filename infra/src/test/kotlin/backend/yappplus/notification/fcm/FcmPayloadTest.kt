package backend.yappplus.notification.fcm

import backend.yappplus.notification.application.PushMessage
import backend.yappplus.notification.application.*
import backend.yappplus.post.application.PostPushMessage
import backend.yappplus.notification.SessionReminderKind
import java.time.Instant
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FcmPayloadTest : FunSpec({
    test("Firebase SDK 기본 직렬화기와 바이트 계산 직렬화기가 일치한다") {
        com.google.firebase.internal.ApiClientUtils.getDefaultJsonFactory().javaClass shouldBe com.google.api.client.json.jackson2.JacksonFactory.getDefaultInstance().javaClass
    }
    test("신규 스냅샷은 기존 source와 ID를 보존하고 공통·APNs 제목본문 및 HOME 목적지가 일치한다") {
        val now = Instant.parse("2026-11-21T05:10:00Z")
        val push = NotificationPushPayload("오늘 세션 출석이 아직 확인되지 않았어요.", "세션 · 출석을 인증해 주세요.", NotificationNavigationTarget.HOME)
        val message = buildNotificationMessage(PushMessage(13, "기존 목록 본문", "token", 42, SessionReminderKind.AFTER_REGULAR_START, now.plusSeconds(600), payload = push), now)
        message.field("notification")!!.field("title") shouldBe push.title
        message.field("notification")!!.field("body") shouldBe push.body
        val wire = com.google.api.client.json.jackson2.JacksonFactory.getDefaultInstance().let { it.fromString(it.toString(message), Map::class.java) }
        val apns = wire["apns"] as Map<*, *>
        val alert = ((apns["payload"] as Map<*, *>)["aps"] as Map<*, *>)["alert"] as Map<*, *>
        alert["title"] shouldBe push.title
        alert["body"] shouldBe push.body
        message.field("data") shouldBe mapOf("notificationId" to "13", "source" to "SESSION_REMINDER", "sessionId" to "42", "reminderKind" to "AFTER_REGULAR_START", "navigationTarget" to "HOME")
    }
    test("일반·세 공지 유형·정산 신규 문구는 목록 원문과 분리하고 ID는 문자열로 보존한다") {
        val general = buildNotificationMessage(PushMessage(1, "운영진 입력", "token", payload = NotificationPushPolicy.general("운영진 입력")))
        general.field("notification")!!.field("title") shouldBe "운영진 알림"
        general.field("data") shouldBe mapOf("notificationId" to "1", "navigationTarget" to "NOTIFICATION_LIST", "source" to "GENERAL")
        listOf("SESSION" to "새 세션 공지가 올라왔어요", "OPERATION" to "새 공지가 올라왔어요.", "ASSIGNMENT" to "새 과제가 올라왔어요").forEach { (category, title) ->
            val push = NotificationPushPolicy.post(category, "발행 제목", java.time.LocalDate.parse("2026-12-01"))
            val message = buildPostMessage(PostPushMessage(42, 93, "원래 제목", "token", push))
            message.field("notification")!!.field("title") shouldBe title
            message.field("notification")!!.field("body") shouldBe if(category == "ASSIGNMENT") "발행 제목 · 2026.12.01까지" else "발행 제목"
            message.field("data") shouldBe mapOf("source" to "POST", "postId" to "42", "postPushDeliveryId" to "93", "navigationTarget" to "POST_DETAIL")
        }
        NotificationPushPolicy.settlement("뒤풀이", "회원", 1234, "CREATED").body shouldBe "뒤풀이 · 1234원"
        NotificationPushPolicy.settlement("뒤풀이", "회원", 1234, "REMINDER").body shouldBe "뒤풀이 · 회원님에게 1234원"
    }
    test("번개 일정 변경 푸시는 시간이 미정이면 해당 문구와 번개 상세 이동 정보를 보낸다") {
        val push = NotificationPushPolicy.impromptuSchedule("한강 러닝", java.time.LocalDate.parse("2027-01-01"), null)
            .copy(impromptuId = 42)
        val message = buildNotificationMessage(PushMessage(13, push.body, "token", payload = push))
        message.field("notification")!!.field("title") shouldBe "번개 일정이 바뀌었어요"
        message.field("notification")!!.field("body") shouldBe "한강 러닝 · 2027-01-01 시간 미정"
        message.field("data") shouldBe mapOf(
            "notificationId" to "13", "source" to "IMPROMPTU_SCHEDULE",
            "navigationTarget" to "IMPROMPTU_DETAIL", "impromptuId" to "42",
        )
    }
    test("실제 UTF8 payload 한도를 넘으면 자격증명 조회나 외부 호출 없이 영구 실패이며 긴 토큰은 예산에서 제외한다") {
        val payload = NotificationPushPayload("제목", "😀".repeat(1100), NotificationNavigationTarget.NOTIFICATION_LIST)
        val sender = FcmSenderAdapter(true, "", "local", "")
        sender.sendWithRetryAfter(PushMessage(1, "목록", "token", payload = payload)).result shouldBe PushResult.PERMANENT_FAILURE
        sender.sendPostWithRetryAfter(PostPushMessage(1, 2, "원문", "token", payload)).result shouldBe PushResult.PERMANENT_FAILURE
        buildNotificationMessage(PushMessage(1, "정상", "x".repeat(4096), payload = NotificationPushPolicy.general("정상"))).field("token") shouldBe "x".repeat(4096)
    }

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
