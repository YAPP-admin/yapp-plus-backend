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

    test("결석 접수 기한과 별개로 일반 감점은 시작 48시간 전까지 보고한 경우만 적용한다") {
        val deadline = start.minusSeconds(48 * 3600)
        fun absent(at: Instant) = input(arrivedAt = null, status = AttendancePresenceStatus.ABSENT,
            reports = AttendanceReportTimes(absent = at), closed = true)
        AttendanceScore.delta(absent(deadline)) shouldBe -12
        AttendanceScore.delta(absent(deadline.plusNanos(1))) shouldBe -20
        AttendanceScore.delta(absent(start.minusNanos(1))) shouldBe -20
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

    test("운영진 출석 정정은 보존된 사건 시각을 감점과 횟수에서 제외한다") {
        AttendanceScore.result(input(arrivedAt = start.plusSeconds(3600), leftAt = end.minusSeconds(3600))
            .copy(staffOverrideStatus = AttendancePresenceStatus.PRESENT)) shouldBe AttendanceScoreResult(0, 1, 0, 0, 0)
    }

    test("운영진 지각 정정은 세 시간 초과 도착을 지각으로 유지하고 마지막 감점 구간을 쓴다") {
        val arrived = start.plusSeconds(10801)
        val original = input(arrivedAt = arrived, status = AttendancePresenceStatus.LATE_ONE_HOUR)
        AttendanceScore.result(original.copy(staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)) shouldBe
            AttendanceScoreResult(-14, 1, 1, 0, 0)
        AttendanceScore.result(original.copy(reports = AttendanceReportTimes(late = start), staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)) shouldBe
            AttendanceScoreResult(-8, 1, 1, 0, 0)
    }

    test("운영진 조퇴 정정은 세 시간 초과 퇴장을 조퇴로 유지한다") {
        AttendanceScore.result(input(leftAt = end.minusSeconds(10801), status = AttendancePresenceStatus.EARLY_LEAVE)
            .copy(staffOverrideStatus = AttendancePresenceStatus.EARLY_LEAVE)) shouldBe AttendanceScoreResult(-14, 1, 0, 0, 1)
    }

    test("운영진 지각과 보존된 세 시간 초과 조퇴를 함께 감점하고 센다") {
        AttendanceScore.result(input(arrivedAt = start.plusSeconds(60), leftAt = end.minusSeconds(10801), status = AttendancePresenceStatus.LATE_ONE_HOUR)
            .copy(staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)) shouldBe AttendanceScoreResult(-24, 1, 1, 0, 1)
    }

    test("자동 결석 승격은 지각과 조퇴를 별도 횟수로 세지 않는다") {
        AttendanceScore.result(input(arrivedAt = start.plusSeconds(10801), leftAt = end.minusSeconds(60))) shouldBe
            AttendanceScoreResult(-20, 0, 0, 1, 0)
    }

    test("운영진 출석 정정의 이력 표시도 보존된 사건 시각과 무관하게 출석이다") {
        AttendanceScore.displayStatus(input(arrivedAt = start.plusSeconds(3600), leftAt = end.minusSeconds(3600))
            .copy(staffOverrideStatus = AttendancePresenceStatus.PRESENT)) shouldBe AttendanceDisplayStatus.PRESENT
    }

    test("운영진 지각과 조퇴 정정은 1분 미만 사건에 첫 감점 구간을 적용한다") {
        AttendanceScore.delta(input(arrivedAt = start.plusSeconds(59))
            .copy(staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)) shouldBe -10
        AttendanceScore.delta(input(leftAt = end.minusSeconds(59))
            .copy(staffOverrideStatus = AttendancePresenceStatus.EARLY_LEAVE)) shouldBe -10
    }

    test("운영진 지각의 이력 표시는 남은 조퇴 시각과 무관하게 지각이다") {
        val value = input(arrivedAt = start.plusSeconds(60), leftAt = end.minusSeconds(10801))
            .copy(staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)
        AttendanceScore.displayStatus(value) shouldBe AttendanceDisplayStatus.LATE
        AttendanceScore.result(value) shouldBe AttendanceScoreResult(-24, 1, 1, 0, 1)
    }

    test("수동 정정이 없으면 동시 지각과 조퇴 및 최종 결석을 실제 시각으로 표시한다") {
        AttendanceScore.displayStatus(input(arrivedAt = start.plusSeconds(60), leftAt = end.minusSeconds(60))) shouldBe
            AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
        AttendanceScore.displayStatus(input(arrivedAt = start.plusSeconds(10801), leftAt = end.minusSeconds(60))) shouldBe
            AttendanceDisplayStatus.ABSENT
    }

    test("지각과 조퇴 사건을 분리하고 합계가 확정 감점과 일치한다") {
        val evaluation = AttendanceScore.evaluate(input(
            arrivedAt = start.plusSeconds(3601), leftAt = end.minusSeconds(60),
            reports = AttendanceReportTimes(late = start, earlyLeave = end.minusSeconds(120)),
        ))
        evaluation.incidents shouldBe listOf(
            AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, -8),
            AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, -4),
        )
        evaluation.result shouldBe AttendanceScoreResult(-12, 1, 1, 0, 1)
    }

    test("운영진 정정은 사건 목록에도 우선하며 자동 결석 승격은 결석 사건 한 건이다") {
        val base = input(arrivedAt = start.plusSeconds(10801), leftAt = end.minusSeconds(60))
        AttendanceScore.evaluate(base).incidents shouldBe listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.ABSENT, -20))
        AttendanceScore.evaluate(base.copy(staffOverrideStatus = AttendancePresenceStatus.PRESENT)).incidents shouldBe emptyList()
        AttendanceScore.evaluate(base.copy(staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)).incidents shouldBe
            listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, -14),
                AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, -10))
    }

    listOf(
        AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR to (-4 to -10),
        AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR to (-8 to -14),
    ).forEach { (status, penalties) ->
        test("운영진 $status 선택은 실제 조퇴 길이보다 우선하며 보고는 실제 퇴장으로 판단한다") {
            listOf(1L, 59L, 60L, 3600L, 3601L, 10801L).forEach { seconds ->
                val left = end.minusSeconds(seconds)
                val original = input(leftAt = left, status = status).copy(staffOverrideStatus = status)
                AttendanceScore.result(original) shouldBe AttendanceScoreResult(penalties.second, 1, 0, 0, 1)
                AttendanceScore.delta(original.copy(reports = AttendanceReportTimes(earlyLeave = left.minusNanos(1)))) shouldBe penalties.first
                AttendanceScore.delta(original.copy(reports = AttendanceReportTimes(earlyLeave = left))) shouldBe penalties.second
                AttendanceScore.delta(original.copy(reports = AttendanceReportTimes(earlyLeave = left.plusNanos(1)))) shouldBe penalties.second
                AttendanceScore.delta(original.copy(reports = AttendanceReportTimes(late = start, absent = start.minusSeconds(172800)))) shouldBe penalties.second
                AttendanceScore.displayStatus(original) shouldBe AttendanceDisplayStatus.EARLY_LEAVE
                AttendanceScore.evaluate(original).incidents shouldBe listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, penalties.second))
            }
        }
        test("운영진 $status 조퇴와 실제 지각은 각각 계산하고 마감 전후 결과가 같다") {
            val original = input(arrivedAt = start.plusSeconds(3601), leftAt = end.minusSeconds(60), status = status,
                reports = AttendanceReportTimes(late = start, earlyLeave = start)).copy(staffOverrideStatus = status)
            AttendanceScore.result(original) shouldBe AttendanceScoreResult(-8 + penalties.first, 1, 1, 0, 1)
            AttendanceScore.evaluate(original).incidents shouldBe listOf(
                AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, -8),
                AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, penalties.first),
            )
            AttendanceScore.evaluate(original.copy(closed = true)) shouldBe AttendanceScore.evaluate(original)
            AttendanceScore.displayStatus(original) shouldBe AttendanceDisplayStatus.EARLY_LEAVE
        }
        test("운영진 $status 정정도 실제 도착이나 퇴장이 없으면 점수를 확정하지 않는다") {
            val original = input(leftAt = end.minusSeconds(60), status = status).copy(staffOverrideStatus = status)
            AttendanceScore.delta(original.copy(earlyLeaveAt = null, closed = true)) shouldBe null
            AttendanceScore.delta(original.copy(checkedInAt = null, closed = true)) shouldBe null
        }
    }
    test("기존 일반 조퇴는 신규 선택 구간으로 바꾸지 않고 실제 한 시간 경계를 유지한다") {
        fun legacy(seconds: Long) = input(leftAt = end.minusSeconds(seconds), status = AttendancePresenceStatus.EARLY_LEAVE)
            .copy(staffOverrideStatus = AttendancePresenceStatus.EARLY_LEAVE)
        AttendanceScore.delta(legacy(3600)) shouldBe -10
        AttendanceScore.delta(legacy(3601)) shouldBe -14
        AttendanceScore.delta(legacy(10801)) shouldBe -14
        AttendanceScore.delta(input(leftAt = end.minusSeconds(10801))) shouldBe -20
    }

})
