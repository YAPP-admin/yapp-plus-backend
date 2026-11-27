package backend.yappplus.attendance

import backend.yappplus.attendance.StaffAttendanceSelection.Companion.ABSENT
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.EARLY_LEAVE_ONE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.EARLY_LEAVE_THREE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.LATE_ONE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.LATE_THREE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.PRESENT
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.UNEXCUSED_ABSENT
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.UNEXCUSED_EARLY_LEAVE_ONE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.UNEXCUSED_EARLY_LEAVE_THREE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.UNEXCUSED_LATE_ONE_HOUR
import backend.yappplus.attendance.StaffAttendanceSelection.Companion.UNEXCUSED_LATE_THREE_HOUR
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class StaffExplicitAttendanceScoreTest : FunSpec({
    val start = Instant.parse("2026-10-17T05:00:00Z")
    val end = start.plusSeconds(4 * 3600)
    fun input(states: Set<StaffAttendanceSelection>, reports: AttendanceReportTimes = AttendanceReportTimes()) =
        AttendanceScoreInput(
            start, end, AttendancePresenceStatus.ABSENT, start.plusSeconds(18000), end.minusSeconds(30),
            reports = reports, closed = true,
            staffOverridePolicyVersion = AttendanceScorePolicyVersion.STAFF_EXPLICIT_SELECTION,
            explicitStaffOverride = StaffAttendanceOverride(states, end.plusSeconds(3600)),
        )

    test("열한 가지 명시 상태는 사전 보고와 실제 시각 및 기록 시각을 무시하고 지정 점수를 적용한다") {
        val expected = mapOf(
            PRESENT to 0, ABSENT to -12, UNEXCUSED_ABSENT to -20,
            LATE_ONE_HOUR to -4, LATE_THREE_HOUR to -8, UNEXCUSED_LATE_ONE_HOUR to -10, UNEXCUSED_LATE_THREE_HOUR to -14,
            EARLY_LEAVE_ONE_HOUR to -4, EARLY_LEAVE_THREE_HOUR to -8,
            UNEXCUSED_EARLY_LEAVE_ONE_HOUR to -10, UNEXCUSED_EARLY_LEAVE_THREE_HOUR to -14,
        )
        expected.forEach { (status, score) ->
            AttendanceScore.delta(input(setOf(status))) shouldBe score
            AttendanceScore.delta(input(setOf(status), AttendanceReportTimes(start.minusSeconds(172800), start.minusSeconds(172800), start.minusSeconds(172800)))) shouldBe score
        }
    }

    test("지각과 조퇴를 함께 선택하면 감점을 합산하고 마지막 선택에서 빠진 사건은 반영하지 않는다") {
        val both = input(setOf(LATE_ONE_HOUR, UNEXCUSED_EARLY_LEAVE_THREE_HOUR))
        AttendanceScore.evaluate(both).result shouldBe AttendanceScoreResult(-18, 1, 1, 0, 1)
        AttendanceScore.displayStatus(both) shouldBe AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
        AttendanceScore.evaluate(input(setOf(LATE_ONE_HOUR))).result shouldBe AttendanceScoreResult(-4, 1, 1, 0, 0)
    }

    test("새 객체 선택은 선택별 구분과 사유를 보존하고 무단 결석은 -20점이다") {
        val late = StaffAttendanceSelection(
            StaffAttendanceSelectionType.LATE,
            StaffAttendancePenaltyCategory.REGULAR,
            StaffAttendanceDurationBand.ONE_HOUR,
            "지각 사유",
        )
        val earlyLeave = StaffAttendanceSelection(
            StaffAttendanceSelectionType.EARLY_LEAVE,
            StaffAttendancePenaltyCategory.UNAUTHORIZED,
            StaffAttendanceDurationBand.THREE_HOURS,
            "조퇴 사유",
        )
        val override = StaffAttendanceOverride(setOf(late, earlyLeave), end.plusSeconds(3600))
        override.selections.map { it.reason } shouldBe listOf("지각 사유", "조퇴 사유")
        AttendanceScore.delta(input(override.selections)) shouldBe -18
        AttendanceScore.delta(input(setOf(StaffAttendanceSelection.UNEXCUSED_ABSENT))) shouldBe -20
    }

    test("출석과 결석은 단독이며 지각과 조퇴는 각각 한 상태까지만 선택한다") {
        listOf(
            emptySet(), setOf(PRESENT, ABSENT), setOf(ABSENT, LATE_ONE_HOUR),
            setOf(EARLY_LEAVE_ONE_HOUR, UNEXCUSED_EARLY_LEAVE_ONE_HOUR), setOf(LATE_ONE_HOUR, LATE_THREE_HOUR),
            setOf(LATE_ONE_HOUR, EARLY_LEAVE_ONE_HOUR, UNEXCUSED_ABSENT),
        ).forEach { shouldThrow<IllegalArgumentException> { StaffAttendanceOverride(it, start) } }
    }
})
