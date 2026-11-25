package backend.yappplus.attendance

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class StaffSelectedAttendanceScoreTest : FunSpec({
    val start = Instant.parse("2026-11-21T05:00:00Z")
    val end = start.plusSeconds(5 * 3600)
    fun selected(status: AttendancePresenceStatus, arrived: Instant? = null, left: Instant? = null,
                 reports: AttendanceReportTimes = AttendanceReportTimes()) = AttendanceScoreInput(
        start, end, status, arrived, left, reports, true, status, AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS)

    test("신규 수동 상태는 실제 시각 없이도 선택 구간 한 사건만 확정한다") {
        mapOf(AttendancePresenceStatus.PRESENT to 0, AttendancePresenceStatus.EXCUSED_ABSENCE to 0,
            AttendancePresenceStatus.LATE_ONE_HOUR to -10, AttendancePresenceStatus.LATE_THREE_HOUR to -14,
            AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR to -10, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR to -14,
            AttendancePresenceStatus.EARLY_LEAVE to -10, AttendancePresenceStatus.ABSENT to -20).forEach { (status, delta) ->
            val evaluation = AttendanceScore.evaluate(selected(status))
            evaluation.result.delta shouldBe delta
            evaluation.incidents.sumOf { it.delta } shouldBe delta
            evaluation.result.attendanceCount shouldBe if (status == AttendancePresenceStatus.ABSENT) 0 else 1
        }
    }
    test("명시 구간은 남아 있는 다른 사건과 실제 시간이 선택 구간과 달라도 단독 적용한다") {
        val input = selected(AttendancePresenceStatus.LATE_ONE_HOUR, start.plusSeconds(10801), end.minusSeconds(7200))
        AttendanceScore.evaluate(input).let {
            it.result.delta shouldBe -10
            it.result.lateCount shouldBe 1
            it.result.earlyLeaveCount shouldBe 0
            it.incidents.map { incident -> incident.type } shouldBe listOf(AttendanceScoreIncidentType.LATE)
        }
        AttendanceScore.evaluate(input.copy(staffOverrideStatus = AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR)).let {
            it.result.delta shouldBe -10
            it.result.lateCount shouldBe 0
            it.result.earlyLeaveCount shouldBe 1
        }
    }
    test("사건 시각이 없으면 동종 최신 보고가 시작 전일 때만 일반 감점한다") {
        listOf(AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR).forEach { status ->
            val before = AttendanceReportTimes(late = start.minusNanos(1), earlyLeave = start.minusNanos(1))
            AttendanceScore.delta(selected(status, reports = before)) shouldBe -4
            AttendanceScore.delta(selected(status, reports = AttendanceReportTimes(late = start, earlyLeave = start))) shouldBe -10
            val other = if (status == AttendancePresenceStatus.LATE_ONE_HOUR) AttendanceReportTimes(earlyLeave = start.minusSeconds(1)) else AttendanceReportTimes(late = start.minusSeconds(1))
            AttendanceScore.delta(selected(status, reports = other)) shouldBe -10
        }
    }
    test("실제 사건 시각이 있으면 시작 시각 대신 그 사건보다 엄격히 앞선 보고만 인정한다") {
        val actual = start.plusSeconds(1800)
        AttendanceScore.delta(selected(AttendancePresenceStatus.LATE_THREE_HOUR, actual,
            reports = AttendanceReportTimes(late = actual.minusNanos(1)))) shouldBe -8
        AttendanceScore.delta(selected(AttendancePresenceStatus.LATE_THREE_HOUR, actual,
            reports = AttendanceReportTimes(late = actual))) shouldBe -14
        AttendanceScore.delta(selected(AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR, left = actual,
            reports = AttendanceReportTimes(earlyLeave = actual.minusNanos(1)))) shouldBe -8
    }
    test("기존 조퇴 별칭은 퇴장 시각 없으면 한 시간이고 있으면 실제 남은 시간의 기존 구간이다") {
        AttendanceScore.delta(selected(AttendancePresenceStatus.EARLY_LEAVE)) shouldBe -10
        AttendanceScore.delta(selected(AttendancePresenceStatus.EARLY_LEAVE, left = end.minusSeconds(3601))) shouldBe -14
        AttendanceScore.delta(selected(AttendancePresenceStatus.EARLY_LEAVE, left = end.minusSeconds(1))) shouldBe -10
    }
    test("legacy 수동 복합 감점과 일반 자동 판정은 신규 버전 도입 후에도 그대로다") {
        val legacy = selected(AttendancePresenceStatus.LATE_ONE_HOUR, start.plusSeconds(10801), end.minusSeconds(3600))
            .copy(staffOverridePolicyVersion = AttendanceScorePolicyVersion.LEGACY)
        AttendanceScore.delta(legacy) shouldBe -24
        val automatic = legacy.copy(staffOverrideStatus = null)
        AttendanceScore.delta(automatic.copy(staffOverridePolicyVersion = AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS)) shouldBe -20
        AttendanceScore.delta(selected(AttendancePresenceStatus.ABSENT, reports = AttendanceReportTimes(absent = start.minusSeconds(172800)))) shouldBe -12
    }
})
