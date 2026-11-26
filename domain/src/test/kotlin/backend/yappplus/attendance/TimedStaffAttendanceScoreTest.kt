package backend.yappplus.attendance

import backend.yappplus.attendance.StaffAttendanceSelection.ABSENT
import backend.yappplus.attendance.StaffAttendanceSelection.EARLY_LEAVE
import backend.yappplus.attendance.StaffAttendanceSelection.LATE
import backend.yappplus.attendance.StaffAttendanceSelection.PRESENT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class TimedStaffAttendanceScoreTest : FunSpec({
    val start = Instant.parse("2026-10-17T05:00:00Z")
    val end = start.plusSeconds(4 * 3600)
    fun input(at: Instant, states: Set<StaffAttendanceSelection>, reports: AttendanceReportTimes = AttendanceReportTimes()) =
        AttendanceScoreInput(
            start, end, AttendancePresenceStatus.PRESENT, start.plusSeconds(600), end.minusSeconds(600),
            reports = reports, staffOverridePolicyVersion = AttendanceScorePolicyVersion.STAFF_TIMED_SELECTION,
            timedStaffSelection = TimedStaffAttendanceSelection(states, at),
        )

    test("복수 정정은 동일한 시각으로 계산하고 동종 사전 보고만 감점에 반영한다") {
        val at = start.plusSeconds(7200)
        val result = AttendanceScore.evaluate(input(at, setOf(LATE, EARLY_LEAVE), AttendanceReportTimes(late = at.minusSeconds(1), earlyLeave = at)))
        result.result shouldBe AttendanceScoreResult(-22, 1, 1, 0, 1)
        result.incidents shouldBe listOf(
            AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, -8),
            AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, -14),
        )
        AttendanceScore.displayStatus(input(at, setOf(LATE, EARLY_LEAVE))) shouldBe AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
        AttendanceScore.evaluate(input(at, setOf(LATE))).result shouldBe AttendanceScoreResult(-14, 1, 1, 0, 0)
    }

    test("지각과 조퇴는 59초·60초·1시간·3시간 경계를 일관되게 적용한다") {
        listOf(59L to 0, 60L to -10, 3600L to -10, 3601L to -14, 10800L to -14, 10801L to -20).forEach { (seconds, delta) ->
            AttendanceScore.delta(input(start.plusSeconds(seconds), setOf(LATE))) shouldBe delta
            AttendanceScore.delta(input(end.minusSeconds(seconds), setOf(EARLY_LEAVE))) shouldBe delta
        }
        val short = input(start.plusSeconds(59), setOf(LATE, EARLY_LEAVE)).copy(endsAt = start.plusSeconds(120))
        AttendanceScore.evaluate(short).result shouldBe AttendanceScoreResult(-10, 1, 0, 0, 1)
    }

    test("3시간 초과 복수 정정은 결석 보고 48시간 기준으로 결석만 감점한다") {
        val states = setOf(LATE, EARLY_LEAVE)
        val timely = start.minusSeconds(48 * 3600)
        val forcedAbsence = input(start.plusSeconds(10801), states, AttendanceReportTimes(absent = timely))
        AttendanceScore.displayStatus(forcedAbsence) shouldBe AttendanceDisplayStatus.ABSENT
        AttendanceScore.evaluate(forcedAbsence).result shouldBe AttendanceScoreResult(-12, 0, 0, 1, 0)
        AttendanceScore.delta(forcedAbsence.copy(reports = AttendanceReportTimes(absent = timely.plusSeconds(1)))) shouldBe -20
    }

    test("정상 출석이나 결석은 지각·조퇴와 조합할 수 없다") {
        listOf(emptySet(), setOf(LATE, ABSENT), setOf(EARLY_LEAVE, PRESENT), setOf(LATE, EARLY_LEAVE, ABSENT)).forEach {
            shouldThrow<IllegalArgumentException> { TimedStaffAttendanceSelection(it, start) }
        }
    }
})
