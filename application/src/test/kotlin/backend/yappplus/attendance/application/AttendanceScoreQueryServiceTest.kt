package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class AttendanceScoreQueryServiceTest : BehaviorSpec({
    val clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC)
    val start = Instant.parse("2026-10-17T05:00:00Z")
    val end = start.plusSeconds(14400)
    var snapshot = AttendanceScoreSnapshot(listOf(29), true, emptyList())
    val service = AttendanceScoreQueryService(object : AttendanceScoreQueryPort {
        override fun load(userId: UserId, date: LocalDate): AttendanceScoreSnapshot {
            userId shouldBe UserId(7)
            date shouldBe LocalDate.parse("2026-10-26")
            return snapshot
        }
    }, clock)

    given("현재 PLAYER의 확정 출결") {
        `when`("마감 세션이 없으면") {
            then("기본 점수와 영 회를 반환한다") {
                snapshot = AttendanceScoreSnapshot(listOf(29), true, emptyList())
                service.getMine(UserId(7)) shouldBe MyAttendanceScore(29, 100, 0, 0, 0, 0)
            }
        }
        `when`("출석·결석이 여러 회이고 감점 합계가 기본 점수를 넘으면") {
            then("마감 점수만 더하고 총점을 영 점에서 멈춘다") {
                snapshot = AttendanceScoreSnapshot(listOf(29), true, List(6) {
                    AttendanceScoreSession(AttendanceScoreInput(start, end, AttendancePresenceStatus.ABSENT, null, null, closed = true), -20)
                })
                service.getMine(UserId(7)) shouldBe MyAttendanceScore(29, 0, 0, 0, 6, 0)
            }
        }
        `when`("저장된 확정 점수가 최신 정책과 다르면") {
            then("무결성 오류로 차단한다") {
                snapshot = AttendanceScoreSnapshot(listOf(29), true, listOf(
                    AttendanceScoreSession(AttendanceScoreInput(start, end, AttendancePresenceStatus.PRESENT, start, null, closed = true), -20),
                ))
                shouldThrow<AttendanceScoreInconsistentException> { service.getMine(UserId(7)) }
            }
        }
    }
    given("현재 기수 또는 자격이 유효하지 않을 때") {
        then("기수 없음·중복·비PLAYER를 구별한다") {
            snapshot = AttendanceScoreSnapshot(emptyList(), false, emptyList())
            shouldThrow<AttendanceScoreGenerationNotFoundException> { service.getMine(UserId(7)) }
            snapshot = AttendanceScoreSnapshot(listOf(1, 2), false, emptyList())
            shouldThrow<AttendanceScoreGenerationConflictException> { service.getMine(UserId(7)) }
            snapshot = AttendanceScoreSnapshot(listOf(29), false, emptyList())
            shouldThrow<AttendanceScoreNotEligibleException> { service.getMine(UserId(7)) }
        }
    }
})
