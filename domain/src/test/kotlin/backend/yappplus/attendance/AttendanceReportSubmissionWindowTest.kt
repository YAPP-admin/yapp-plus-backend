package backend.yappplus.attendance

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AttendanceReportSubmissionWindowTest : FunSpec({
    val start = Instant.parse("2026-11-21T05:00:00Z")

    test("미마감 세션 시작 직전까지 보고를 허용한다") {
        AttendanceReportSubmissionWindow.isOpen(start, null, start.minusNanos(1)) shouldBe true
    }

    test("시작 정각부터 보고를 거절한다") {
        AttendanceReportSubmissionWindow.isOpen(start, null, start) shouldBe false
        AttendanceReportSubmissionWindow.isOpen(start, null, start.plusNanos(1)) shouldBe false
    }

    test("시작 전이라도 출석이 마감되면 보고를 거절한다") {
        AttendanceReportSubmissionWindow.isOpen(start, start.minusSeconds(60), start.minusSeconds(30)) shouldBe false
    }

    test("마감을 취소해도 시작 시각이 지났으면 보고를 거절한다") {
        AttendanceReportSubmissionWindow.isOpen(start, null, start.plusSeconds(60)) shouldBe false
    }
})
