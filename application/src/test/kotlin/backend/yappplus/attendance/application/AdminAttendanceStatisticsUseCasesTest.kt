package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceScoreIncidentType
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AdminAttendanceStatisticsUseCasesTest : BehaviorSpec({
    val start = Instant.parse("2026-10-17T05:00:00Z")
    val end = start.plusSeconds(14400)
    var members = emptyList<AdminAttendanceStatisticsMember>()
    val service = AdminAttendanceStatisticsService(object : AdminAttendanceStatisticsQueryPort {
        override fun list(generationId: Long, position: Position?): List<AdminAttendanceStatisticsMember> {
            generationId shouldBe 29L
            return members.filter { position == null || it.position == position }
        }

        override fun detail(generationId: Long, membershipId: Long): AdminAttendanceStatisticsMember {
            generationId shouldBe 29L
            return members.single { it.membershipId == membershipId }
        }
    })

    fun member(id: Long, everPlayer: Boolean, sessions: List<AdminConfirmedAttendanceSession> = emptyList()) =
        AdminAttendanceStatisticsMember(id, "회원$id", Position.PM, 29,
            AdminConfirmedAttendanceSnapshot(everPlayer, sessions))

    given("마감 출결을 조회하면") {
        `when`("한 세션에 지각과 조퇴가 동시에 생기고 이후 결석하면") {
            then("출석·사건별 횟수와 원 감점을 분리한다") {
                val both = AdminConfirmedAttendanceSession(3, "팀 세션", start,
                    AttendanceScoreInput(start, end, AttendancePresenceStatus.PRESENT, start.plusSeconds(60), end.minusSeconds(60), closed = true), -20)
                val absent = AdminConfirmedAttendanceSession(4, "정기 세션", start.plusSeconds(86400),
                    AttendanceScoreInput(start.plusSeconds(86400), end.plusSeconds(86400), AttendancePresenceStatus.ABSENT,
                        null, null, closed = true), -20)
                members = listOf(member(11, true, listOf(both, absent)), member(12, false))
                service.list(29, null) shouldBe listOf(
                    AdminAttendanceStatisticsRow(11, "회원11", 29, Position.PM, 60, 1, 1, 1, 1),
                    AdminAttendanceStatisticsRow(12, "회원12", 29, Position.PM, null, 0, 0, 0, 0),
                )
                service.detail(29, 11).deductions.map { it.status to it.delta } shouldBe listOf(
                    AttendanceScoreIncidentType.LATE to -10,
                    AttendanceScoreIncidentType.EARLY_LEAVE to -10,
                    AttendanceScoreIncidentType.ABSENT to -20,
                )
                service.detail(29, 11).deductions.last().checkedInAt shouldBe null
            }
        }
        `when`("감점 합계가 100점을 넘으면") {
            then("총점만 0점으로 제한하고 사건 원 감점은 유지한다") {
                val sessions = (1L..6L).map { id ->
                    AdminConfirmedAttendanceSession(id, "결석 $id", start.plusSeconds(id * 86400),
                        AttendanceScoreInput(start.plusSeconds(id * 86400), end.plusSeconds(id * 86400),
                            AttendancePresenceStatus.ABSENT, null, null, closed = true), -20)
                }
                members = listOf(member(11, true, sessions))
                service.detail(29, 11).totalScore shouldBe 0
                service.detail(29, 11).deductions.map { it.delta } shouldBe List(6) { -20 }
            }
        }
        `when`("저장 점수와 정책이 다르거나 PLAYER 이력 없는 소속에 점수가 있으면") {
            then("무결성 오류로 차단한다") {
                val session = AdminConfirmedAttendanceSession(3, "세션", start,
                    AttendanceScoreInput(start, end, AttendancePresenceStatus.PRESENT, start, null, closed = true), -20)
                members = listOf(member(11, true, listOf(session)))
                shouldThrow<AttendanceScoreInconsistentException> { service.detail(29, 11) }
                members = listOf(member(12, false, listOf(session)))
                shouldThrow<AttendanceScoreInconsistentException> { service.list(29, null) }
            }
        }
    }
    given("기존 마감과 새 수동 정정이 섞인 기수") {
        then("각 저장 버전으로 감점과 사건 횟수를 복원하고 저장 합계 검사를 유지한다") {
            val legacy = AttendanceScoreInput(start, end, AttendancePresenceStatus.LATE_ONE_HOUR,
                start.plusSeconds(10801), end.minusSeconds(60), closed = true,
                staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR)
            val selected = legacy.copy(staffOverridePolicyVersion = backend.yappplus.attendance.AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS)
            val snapshot = AdminConfirmedAttendanceSnapshot(true, listOf(
                AdminConfirmedAttendanceSession(1, "기존 복합", start, legacy, -24),
                AdminConfirmedAttendanceSession(2, "새 단독", start, selected, -10)))
            AdminConfirmedAttendanceCalculator.calculate(snapshot).let {
                it.totalScore shouldBe 66
                it.lateCount shouldBe 2
                it.earlyLeaveCount shouldBe 1
                it.deductions.size shouldBe 3
            }
            shouldThrow<AttendanceScoreInconsistentException> {
                AdminConfirmedAttendanceCalculator.calculate(snapshot.copy(sessions = listOf(
                    AdminConfirmedAttendanceSession(2, "불일치", start, selected, -24))))
            }
        }
    }
})
