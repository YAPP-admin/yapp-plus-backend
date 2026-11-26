package backend.yappplus.attendance

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import backend.yappplus.session.SessionType
import java.time.Instant

class AttendanceVerificationWindowTest : FunSpec({
    val startsAt = Instant.parse("2026-11-28T05:00:00Z")
    val endsAt = Instant.parse("2026-11-28T09:00:00Z")

    test("시작 20분 직전은 닫히고 시작 20분 정각부터 열린다") {
        val opensAt = startsAt.minusSeconds(20 * 60)
        AttendanceVerificationWindow.isOpen(SessionType.REGULAR, startsAt, endsAt, opensAt.minusNanos(1)) shouldBe false
        AttendanceVerificationWindow.isOpen(SessionType.REGULAR, startsAt, endsAt, opensAt) shouldBe true
    }

    test("종료 직전까지 열리고 종료 정각에는 닫힌다") {
        AttendanceVerificationWindow.isOpen(SessionType.REGULAR, startsAt, endsAt, endsAt.minusNanos(1)) shouldBe true
        AttendanceVerificationWindow.isOpen(SessionType.REGULAR, startsAt, endsAt, endsAt) shouldBe false
    }
    test("팀 세션은 시작 직전까지 닫히고 시작 정각부터 종료 직전까지 열린다") {
        AttendanceVerificationWindow.isOpen(SessionType.TEAM, startsAt, endsAt, startsAt.minusNanos(1)) shouldBe false
        AttendanceVerificationWindow.isOpen(SessionType.TEAM, startsAt, endsAt, startsAt) shouldBe true
        AttendanceVerificationWindow.isOpen(SessionType.TEAM, startsAt, endsAt, endsAt.minusNanos(1)) shouldBe true
        AttendanceVerificationWindow.isOpen(SessionType.TEAM, startsAt, endsAt, endsAt) shouldBe false
    }
})
