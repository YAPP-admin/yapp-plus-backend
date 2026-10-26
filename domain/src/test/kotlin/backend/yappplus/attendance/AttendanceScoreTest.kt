package backend.yappplus.attendance

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AttendanceScoreTest : FunSpec({
    val start = Instant.parse("2026-10-17T05:00:00Z")
    val end = start.plusSeconds(4 * 60 * 60)

    fun input(
        arrivedAt: Instant? = start,
        leftAt: Instant? = null,
        status: AttendancePresenceStatus = AttendancePresenceStatus.PRESENT,
        reports: AttendanceReportTimes = AttendanceReportTimes(),
        closed: Boolean = false,
    ) = AttendanceScoreInput(start, end, status, arrivedAt, leftAt, reports, closed)

    test("시작 후 59초는 정상이고 60초부터 지각 감점한다") {
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(59))) shouldBe 0
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(60))) shouldBe -10
    }

    test("정확히 한 시간과 세 시간은 각각 앞 감점 구간에 포함한다") {
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(3600))) shouldBe -10
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(3601))) shouldBe -14
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(10800))) shouldBe -14
    }

    test("지각과 조퇴의 기한 내 보고를 각각 적용해 감점을 합산한다") {
        val reports = AttendanceReportTimes(late = start.plusSeconds(1), earlyLeave = end.minusSeconds(120))
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(60), leftAt = end.minusSeconds(60), reports = reports)) shouldBe -8
    }

    test("보고 시각이 실제 사건 시각과 같으면 일반 감점 자격이 없다") {
        val arrived = start.plusSeconds(60)
        val left = end.minusSeconds(60)
        AttendanceScore.delta(input(arrivedAt = arrived, leftAt = left, reports = AttendanceReportTimes(arrived, left))) shouldBe -20
    }

    test("삼 시간을 초과한 사건은 결석 감점 한 번만 적용한다") {
        val reports = AttendanceReportTimes(absent = start.minusSeconds(48 * 3600))
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(10801), leftAt = end.minusSeconds(60), reports = reports)) shouldBe -12
        AttendanceScore.delta(input(arrivedAt = start, leftAt = end.minusSeconds(10801))) shouldBe -20
    }

    test("보고만 있고 실제 사건이 없으면 감점하지 않는다") {
        AttendanceScore.delta(input(reports = AttendanceReportTimes(late = start.minusSeconds(60), earlyLeave = start))) shouldBe 0
    }

    test("마감 전 미정 점수는 없고 마감 후 미출석은 결석 감점한다") {
        AttendanceScore.delta(input(arrivedAt = null, status = AttendancePresenceStatus.UNDECIDED)) shouldBe null
        AttendanceScore.delta(input(arrivedAt = null, status = AttendancePresenceStatus.UNDECIDED, closed = true)) shouldBe -20
    }

    test("공결은 감점하지 않는다") {
        AttendanceScore.delta(input(arrivedAt = null, status = AttendancePresenceStatus.EXCUSED_ABSENCE)) shouldBe 0
    }
})
