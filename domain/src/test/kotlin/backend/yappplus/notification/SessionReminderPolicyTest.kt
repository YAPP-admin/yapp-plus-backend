package backend.yappplus.notification

import backend.yappplus.session.SessionType
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class SessionReminderPolicyTest : FunSpec({
    val start = Instant.parse("2026-11-21T05:00:00Z")
    test("푸시 전용 문구는 KST 날짜·요일·장소와 종류별 목적지를 사용한다") {
        val day = SessionReminderPolicy.pushContent(SessionReminderKind.DAY_BEFORE_REGULAR, start, "정기 모임", "강남")
        day.title shouldBe "내일 세션이 있어요"
        day.body shouldBe "2026.11.21(토) 14:00 · 강남"
        day.navigationTarget shouldBe "SESSION_SCHEDULE"
        SessionReminderPolicy.pushContent(SessionReminderKind.AFTER_REGULAR_START, start, "정기 모임", "강남").navigationTarget shouldBe "HOME"
        SessionReminderPolicy.pushContent(SessionReminderKind.BEFORE_ATTENDANCE_END, start, "정기 모임", "강남").body shouldBe "정기 모임 · 아직 출석 전이에요"
    }
    test("전날 18시와 한국 날짜 자정을 기준으로 원문 줄바꿈과 시작 시각을 보존한다") {
        val day = SessionReminderPolicy.plans(SessionType.REGULAR, start, start.plusSeconds(14400)).first()
        day.dueAt shouldBe Instant.parse("2026-11-20T09:00:00Z")
        day.validUntil shouldBe Instant.parse("2026-11-20T15:00:00Z")
        day.content shouldBe "내일 세션이 있어요.\n내일 14:00, 정기 세션이 열려요. 늦지 않게 와 주세요."
    }
    test("연도 경계에서도 한국 날짜 전날을 계산한다") {
        val at = Instant.parse("2027-01-01T01:30:00Z")
        val day = SessionReminderPolicy.plans(SessionType.REGULAR, at, at.plusSeconds(3600)).first()
        day.dueAt shouldBe Instant.parse("2026-12-31T09:00:00Z")
        day.content.contains("10:30") shouldBe true
    }
    test("TEAM은 종료 전 알림만 생성한다") {
        val plans = SessionReminderPolicy.plans(SessionType.TEAM, start, start.plusSeconds(14400))
        plans.map { it.kind } shouldBe listOf(SessionReminderKind.BEFORE_ATTENDANCE_END)
        plans.single().dueAt shouldBe start.plusSeconds(13800)
    }
    test("10분 미만 세션은 종료 전 알림을 생략하고 시작 후 알림도 생성하지 않는다") {
        SessionReminderPolicy.plans(SessionType.REGULAR, start, start.plusSeconds(599)).map { it.kind } shouldBe listOf(SessionReminderKind.DAY_BEFORE_REGULAR)
        SessionReminderPolicy.plans(SessionType.TEAM, start, start.plusSeconds(599)) shouldBe emptyList()
    }
    test("정확히 10분 세션의 종료 전 알림은 시작 정각이고 시작 후 알림은 생략한다") {
        val plans = SessionReminderPolicy.plans(SessionType.REGULAR, start, start.plusSeconds(600))
        plans.map { it.kind } shouldBe listOf(SessionReminderKind.DAY_BEFORE_REGULAR, SessionReminderKind.BEFORE_ATTENDANCE_END)
        plans.last().dueAt shouldBe start
    }
    test("20분 세션에는 동일 시각의 서로 다른 두 미출석 알림을 유지한다") {
        val plans = SessionReminderPolicy.plans(SessionType.REGULAR, start, start.plusSeconds(1200)).drop(1)
        plans.size shouldBe 2
        plans.map { it.dueAt } shouldBe listOf(start.plusSeconds(600), start.plusSeconds(600))
        plans.map { it.validUntil }.distinct() shouldBe listOf(start.plusSeconds(1200))
    }
})
