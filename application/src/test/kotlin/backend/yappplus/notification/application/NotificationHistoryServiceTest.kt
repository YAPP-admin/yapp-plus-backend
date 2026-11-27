package backend.yappplus.notification.application

import backend.yappplus.notification.NotificationStatus
import backend.yappplus.notification.NotificationTargetRole
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.time.Instant

class NotificationHistoryServiceTest : FunSpec({
    val time = Instant.parse("2026-11-02T12:00:00Z")

    test("21번째 행이 있을 때 반환한 20번째 행의 키로 다음 페이지를 조회한다") {
        val rows = (21L downTo 1L).map { id ->
            NotificationHistoryRow(id, "알림 $id", NotificationTargetRole.ALL_USERS, null, NotificationStatus.QUEUED, time)
        }
        var requested: NotificationHistoryCursor? = null
        val service = NotificationHistoryService(NotificationHistoryReadPort { cursor, limit ->
            requested = cursor
            rows.filter { cursor == null || it.id < cursor.id }.take(limit)
        })

        val first = service.list(null)
        first.items.shouldHaveSize(20)
        first.items.first().status shouldBe NotificationHistoryStatus.IN_PROGRESS
        first.items.first().position shouldBe "ALL"
        val second = service.list(first.nextCursor)
        requested shouldBe NotificationHistoryCursor(time, 2L)
        second.items.map { it.id } shouldBe listOf(1L)
        second.nextCursor shouldBe null
    }

    test("잘못된 버전과 시각 및 ID 커서를 거절한다") {
        val service = NotificationHistoryService(NotificationHistoryReadPort { _, _ -> emptyList() })
        listOf("", "!", "a".repeat(257), "v2|$time|1", "v1|not-an-instant|1", "v1|$time|0")
            .map { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) }
            .forEach { shouldThrow<InvalidNotificationHistoryCursorException> { service.list(it) } }
    }

    test("작업 상태를 여덟 개 화면 상태로 표현한다") {
        NotificationStatus.entries.forEach { internal ->
            val service = NotificationHistoryService(NotificationHistoryReadPort { _, _ ->
                listOf(NotificationHistoryRow(1, "알림", NotificationTargetRole.PLAYER, null, internal, time))
            })
            val expected = when (internal) {
                NotificationStatus.QUEUED, NotificationStatus.SENDING, NotificationStatus.RETRY_PENDING -> NotificationHistoryStatus.IN_PROGRESS
                else -> NotificationHistoryStatus.valueOf(internal.name)
            }
            service.list(null).items.single().status shouldBe expected
        }
    }
})
