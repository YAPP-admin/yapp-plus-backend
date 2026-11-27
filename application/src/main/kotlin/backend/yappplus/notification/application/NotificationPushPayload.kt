package backend.yappplus.notification.application

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Outbox-owned presentation snapshot; never replaces inbox content. */
data class NotificationPushPayload(val title: String, val body: String, val navigationTarget: NotificationNavigationTarget)

object NotificationPushPolicy {
    fun general(content: String) = NotificationPushPayload("운영진 알림", content, NotificationNavigationTarget.NOTIFICATION_LIST)
    fun post(category: String, title: String, deadline: LocalDate?): NotificationPushPayload = NotificationPushPayload(
        when (category) {
            "SESSION" -> "새 세션 공지가 올라왔어요"
            "ASSIGNMENT" -> "새 과제가 올라왔어요"
            else -> "새 공지가 올라왔어요."
        },
        if (category == "ASSIGNMENT") "$title · ${requireNotNull(deadline).format(DateTimeFormatter.ofPattern("yyyy.MM.dd"))}까지" else title,
        NotificationNavigationTarget.POST_DETAIL,
    )
    fun settlement(afterparty: String, owner: String, amount: Long, kind: String) = NotificationPushPayload(
        if (kind == "CREATED") "${owner}님이 정산을 요청했어요" else "보내지 않은 정산이 있어요",
        if (kind == "CREATED") "$afterparty · ${amount}원" else "$afterparty · ${owner}님에게 ${amount}원",
        NotificationNavigationTarget.SETTLEMENT,
    )
}
