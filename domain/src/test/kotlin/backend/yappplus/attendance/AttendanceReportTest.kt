package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate

class AttendanceReportTest : BehaviorSpec({
    val submittedAt = Instant.parse("2026-10-13T01:00:00Z")

    given("지각과 조퇴를 함께 제출한 미배정 출결 보고") {
        `when`("운영진이 대상 세션을 지정하면") {
            then("배정 상태와 담당 운영진이 기록된다") {
                val report = AttendanceReport(
                    generationId = GenerationId(29),
                    membershipId = MembershipId(1),
                    reportingWeekStart = LocalDate.of(2026, 10, 12),
                    items = setOf(
                        AttendanceReportItem(AttendanceReportType.LATE, "개인 일정"),
                        AttendanceReportItem(AttendanceReportType.EARLY_LEAVE, "귀가 일정"),
                    ),
                    submittedAt = submittedAt,
                )

                report.linkToSession(SessionId(1), StaffId(2), submittedAt.plusSeconds(60))

                report.resolutionStatus shouldBe AttendanceReportResolutionStatus.LINKED_TO_SESSION
                report.targetSessionId shouldBe SessionId(1)
                report.resolvedByStaffId shouldBe StaffId(2)
            }
        }
    }

    given("결석 보고") {
        `when`("지각을 함께 제출하면") {
            then("상호 모순되는 보고이므로 실패한다") {
                shouldThrow<IllegalArgumentException> {
                    AttendanceReport(
                        generationId = GenerationId(29),
                        membershipId = MembershipId(1),
                        reportingWeekStart = LocalDate.of(2026, 10, 12),
                        items = setOf(
                            AttendanceReportItem(AttendanceReportType.ABSENT, "불참"),
                            AttendanceReportItem(AttendanceReportType.LATE, "지각"),
                        ),
                        submittedAt = submittedAt,
                    )
                }
            }
        }
    }
})
