package backend.yappplus.notification

import backend.yappplus.session.SessionType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Stable client values for navigation and logical per-session deduplication. */
enum class SessionReminderKind { DAY_BEFORE_REGULAR, BEFORE_ATTENDANCE_END, AFTER_REGULAR_START }

data class SessionReminderPlan(val kind: SessionReminderKind, val dueAt: Instant, val validUntil: Instant, val content: String)

object SessionReminderPolicy {
    private val SEOUL = ZoneId.of("Asia/Seoul")
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")

    data class PushContent(val title: String, val body: String, val navigationTarget: String)

    fun pushContent(kind: SessionReminderKind, startsAt: Instant, name: String, location: String?): PushContent {
        val start = startsAt.atZone(SEOUL)
        return when (kind) {
            SessionReminderKind.DAY_BEFORE_REGULAR -> PushContent("내일 세션이 있어요",
                "${start.format(DateTimeFormatter.ofPattern("yyyy.MM.dd(E) HH:mm", java.util.Locale.KOREAN))} · ${location.orEmpty()}", "SESSION_SCHEDULE")
            SessionReminderKind.AFTER_REGULAR_START -> PushContent("오늘 세션 출석이 아직 확인되지 않았어요.", "$name · 출석을 인증해 주세요.", "HOME")
            SessionReminderKind.BEFORE_ATTENDANCE_END -> PushContent("10분 뒤 출석이 마감돼요", "$name · 아직 출석 전이에요", "HOME")
        }
    }

    fun plans(type: SessionType, startsAt: Instant, endsAt: Instant): List<SessionReminderPlan> {
        require(endsAt > startsAt) { "Session end must follow start." }
        return buildList {
            if (type == SessionType.REGULAR) {
                val start = startsAt.atZone(SEOUL)
                add(SessionReminderPlan(SessionReminderKind.DAY_BEFORE_REGULAR,
                    start.toLocalDate().minusDays(1).atTime(18, 0).atZone(SEOUL).toInstant(),
                    start.toLocalDate().atStartOfDay(SEOUL).toInstant(),
                    "내일 세션이 있어요.\n내일 ${start.format(TIME)}, 정기 세션이 열려요. 늦지 않게 와 주세요."))
            }
            val beforeEnd = endsAt.minusSeconds(600)
            if (beforeEnd >= startsAt) add(SessionReminderPlan(SessionReminderKind.BEFORE_ATTENDANCE_END,
                beforeEnd, endsAt, "10분 뒤에 출석 체크가 끝나요. 얼른 출석해 주세요."))
            val afterStart = startsAt.plusSeconds(600)
            if (type == SessionType.REGULAR && afterStart < endsAt) add(SessionReminderPlan(SessionReminderKind.AFTER_REGULAR_START,
                afterStart, endsAt, "오늘 세션 출석이 아직 확인되지 않았어요."))
        }
    }
}
