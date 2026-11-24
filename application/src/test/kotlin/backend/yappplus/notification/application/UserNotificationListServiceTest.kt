package backend.yappplus.notification.application

import backend.yappplus.notification.SessionReminderKind
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.Base64

class UserNotificationListServiceTest : BehaviorSpec({
    val at = Instant.parse("2026-11-01T15:00:00Z")
    val rows = (1L..21L).map { UserNotificationRow(it, "알림 $it", at) }.reversed()
    var requestedUser = 0L
    var requestedAnchor: UserNotificationAnchor? = null
    val service = UserNotificationListService(UserNotificationListPort { userId, anchor, limit ->
        requestedUser = userId
        requestedAnchor = anchor
        rows.filter { anchor == null || it.id < anchor.recipientId }.take(limit)
    })

    given("수신 기록이 21건이면") {
        then("한국 날짜의 첫 20건과 마지막 항목 커서를 제공하고 다음 페이지를 이어 조회한다") {
            val first = service.find(7, null)
            first.items.size shouldBe 20
            first.items.first().id shouldBe 21
            first.items.first().sentDate.toString() shouldBe "2026-11-02"
            first.items.last().id shouldBe 2
            val second = service.find(7, first.nextCursor)
            requestedUser shouldBe 7
            requestedAnchor shouldBe UserNotificationAnchor(at, 2)
            second.items.map { it.id } shouldBe listOf(1L)
            second.nextCursor shouldBe null
        }
    }

    given("커서가 다른 사용자에게 발급되었거나 형식이 잘못되면") {
        then("조회 전에 잘못된 커서로 거부한다") {
            val cursor = service.find(7, null).nextCursor
            shouldThrow<InvalidUserNotificationCursorException> { service.find(8, cursor) }
            listOf("", "not-base64!", "a".repeat(257), "v1|7|bad|1", "v1|7|$at|0", "v1|7|$at|1|extra", "v1|7|+1000000000-12-31T23:59:59Z|1")
                .map { if ('|' in it) Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) else it }
                .forEach { shouldThrow<InvalidUserNotificationCursorException> { service.find(7, it) } }
        }
    }

    given("세션 자동 알림 수신 기록") {
        then("기존 날짜와 커서 형식을 유지하며 세션 이동 식별자와 종류를 전달한다") {
            val row = UserNotificationRow(25, "세션 안내", at, UserNotificationType.SESSION_REMINDER,
                sessionId = 42, reminderKind = SessionReminderKind.AFTER_REGULAR_START)
            val item = UserNotificationListService(UserNotificationListPort { _, _, _ -> listOf(row) }).find(7, null).items.single()
            item.type shouldBe UserNotificationType.SESSION_REMINDER
            item.sessionId shouldBe 42
            item.reminderKind shouldBe SessionReminderKind.AFTER_REGULAR_START
            item.postId shouldBe null
            item.sentDate.toString() shouldBe "2026-11-02"
        }
    }

    given("본인 수신 기록이 없으면") {
        then("빈 목록과 null 커서를 반환한다") {
            UserNotificationListService(UserNotificationListPort { _, _, _ -> emptyList() })
                .find(7, null) shouldBe UserNotificationPage(emptyList(), null)
        }
    }
})
