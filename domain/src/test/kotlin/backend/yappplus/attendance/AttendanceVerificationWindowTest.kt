package backend.yappplus.attendance

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AttendanceVerificationWindowTest : FunSpec({
    val startsAt = Instant.parse("2026-11-28T05:00:00Z")
    val endsAt = Instant.parse("2026-11-28T09:00:00Z")

    test("시작 20분 직전은 닫히고 시작 20분 정각부터 열린다") {
        val opensAt = startsAt.minusSeconds(20 * 60)
        AttendanceVerificationWindow.isOpen(startsAt, endsAt, opensAt.minusNanos(1)) shouldBe false
        AttendanceVerificationWindow.isOpen(startsAt, endsAt, opensAt) shouldBe true
    }

    test("종료 직전까지 열리고 종료 정각에는 닫힌다") {
        AttendanceVerificationWindow.isOpen(startsAt, endsAt, endsAt.minusNanos(1)) shouldBe true
        AttendanceVerificationWindow.isOpen(startsAt, endsAt, endsAt) shouldBe false
    }
})
