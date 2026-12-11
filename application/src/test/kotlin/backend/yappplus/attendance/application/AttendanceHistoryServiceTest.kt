package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceReportTimes
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.SessionType
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AttendanceHistoryServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-26T05:00:00Z")
    val rows = (1L..21L).map { index ->
        AttendanceHistoryRow(index, "세션$index", SessionType.REGULAR, now.minusSeconds(index), now.plusSeconds(3600),
            false, AttendancePresenceStatus.UNDECIDED, null, null, null, null, null)
    }
    val port = CapturingAttendanceHistoryPort(rows)
    val service = AttendanceHistoryService(port, Clock.fixed(now, ZoneOffset.UTC))

    given("지각 보고 후 지각하고 조퇴 보고 없이 조퇴한 출결") {
        then("일반 지각과 무단 조퇴를 두 항목으로 표시한다") {
            val row = rows.first().copy(
                startsAt = now.minusSeconds(7200),
                endsAt = now.plusSeconds(7200),
                presenceStatus = AttendancePresenceStatus.PRESENT,
                checkedInAt = now.minusSeconds(5400),
                earlyLeaveAt = now,
                reports = AttendanceReportTimes(late = now.minusSeconds(7500)),
            )
            val history = AttendanceHistoryService(CapturingAttendanceHistoryPort(listOf(row)), Clock.fixed(now, ZoneOffset.UTC))
            history.find(UserId(1), null).items.single().attendanceDetails shouldBe
                listOf("LATE_ONE_HOUR", "UNEXCUSED_EARLY_LEAVE_THREE_HOUR")
        }
    }

    given("21개의 시작한 세션이 있으면") {
        `when`("첫 페이지를 조회하면") {
            val result = service.find(UserId(1), null)
            then("20개를 반환하고 마지막 반환 항목으로 다음 cursor를 만든다") {
                result.items.size shouldBe 20
                result.items.first().attendanceDetails shouldBe listOf("UNDECIDED")
                (result.nextCursor != null) shouldBe true
                port.lastLimit shouldBe 21
            }
            then("다른 사용자는 그 cursor를 사용할 수 없다") {
                shouldThrow<InvalidAttendanceHistoryCursorException> { service.find(UserId(2), result.nextCursor) }
            }
        }
    }
})

private class CapturingAttendanceHistoryPort(private val rows: List<AttendanceHistoryRow>) : AttendanceHistoryQueryPort {
    var lastLimit: Int = 0
    override fun find(userId: UserId, now: Instant, anchor: AttendanceHistoryAnchor?, limit: Int): AttendanceHistoryQueryResult {
        lastLimit = limit
        return AttendanceHistoryQueryResult(1, AttendanceHistorySummary(21, 21), rows)
    }
}
