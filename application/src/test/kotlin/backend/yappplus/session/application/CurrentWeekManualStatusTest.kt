package backend.yappplus.session.application

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class CurrentWeekManualStatusTest : FunSpec({
    val start = Instant.parse("2026-11-25T05:00:00Z")
    val session = GenerationSession(SessionId(1), GenerationId(1), "선택된 세션", SessionType.TEAM, start, start.plusSeconds(3600), null)
    fun result(status: AttendancePresenceStatus?, checked: Boolean, eligible: Boolean = true): CurrentWeekAttendanceStatus? {
        val port = object : CurrentWeekSessionQueryPort {
            override fun findActiveGenerationIds(onDate: LocalDate) = listOf(GenerationId(1))
            override fun findActiveSessions(generationId: GenerationId, startsAtInclusive: Instant, startsAtExclusive: Instant) = listOf(session)
            override fun findNextSession(generationId: GenerationId, notBefore: Instant): GenerationSession? = error("오늘 후보가 있음")
            override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId) =
                CurrentWeekAttendanceSnapshot(if (eligible) MembershipStatus.PLAYER else MembershipStatus.OB, checked, true, status)
        }
        return CurrentWeekSessionService(port, Clock.fixed(start.plusSeconds(3601), ZoneOffset.UTC)).find(UserId(1)).session?.attendanceStatus
    }
    test("실제 인증 시각 없이 운영진이 인정한 출석 계열은 종료 후에도 확인 대기보다 먼저 완료로 표시한다") {
        listOf(AttendancePresenceStatus.PRESENT, AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR,
            AttendancePresenceStatus.EARLY_LEAVE, AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR).forEach {
            result(it, false) shouldBe CurrentWeekAttendanceStatus.CHECKED_IN
        }
    }
    test("운영진 결석과 공결은 보존된 체크인 시각이 있어도 인증 가능이나 완료로 표시하지 않는다") {
        listOf(AttendancePresenceStatus.ABSENT, AttendancePresenceStatus.EXCUSED_ABSENCE).forEach {
            result(it, true) shouldBe CurrentWeekAttendanceStatus.NOT_OPEN
        }
    }
    test("PLAYER 자격 우선순위와 미판정 수동 상태의 기존 동작을 유지한다") {
        result(AttendancePresenceStatus.PRESENT, false, false) shouldBe CurrentWeekAttendanceStatus.NOT_ELIGIBLE
        result(AttendancePresenceStatus.UNDECIDED, false) shouldBe CurrentWeekAttendanceStatus.PENDING_APPROVAL
        result(AttendancePresenceStatus.UNDECIDED, true) shouldBe CurrentWeekAttendanceStatus.CHECKED_IN
    }
})
