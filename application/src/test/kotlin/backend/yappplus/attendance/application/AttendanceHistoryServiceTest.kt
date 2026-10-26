package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceDisplayStatus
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

    given("21개의 시작한 세션이 있으면") {
        `when`("첫 페이지를 조회하면") {
            val result = service.find(UserId(1), null)
            then("20개를 반환하고 마지막 반환 항목으로 다음 cursor를 만든다") {
                result.items.size shouldBe 20
                result.items.first().attendanceStatus shouldBe AttendanceDisplayStatus.UNDECIDED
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
