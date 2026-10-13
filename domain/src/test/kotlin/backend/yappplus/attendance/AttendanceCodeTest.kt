package backend.yappplus.attendance

import backend.yappplus.session.CohortSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.CohortId
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AttendanceCodeTest : BehaviorSpec({
    given("출석 코드") {
        then("1000부터 9999까지의 네 자리 정수만 허용한다") {
            AttendanceCode(1_000).value shouldBe 1_000
            AttendanceCode(9_999).value shouldBe 9_999
            shouldThrow<IllegalArgumentException> { AttendanceCode(999) }
            shouldThrow<IllegalArgumentException> { AttendanceCode(10_000) }
        }
    }

    given("같은 기수 운영진과 오프라인 세션") {
        val issuedAt = Instant.parse("2026-10-17T04:00:00Z")
        val session = aSession()
        val admin = anAdmin()

        `when`("출석 코드를 최초 발급하면") {
            val state = SessionAttendanceCodeState.issue(
                session = session,
                code = AttendanceCode(1_234),
                issuedBy = admin,
                issuedAt = issuedAt,
            )

            then("revision 1의 현재 상태를 만든다") {
                state.sessionId shouldBe session.id
                state.cohortId shouldBe session.cohortId
                state.currentCode shouldBe AttendanceCode(1_234)
                state.revision shouldBe 1
                state.firstIssuedAt shouldBe issuedAt
                state.lastIssuedAt shouldBe issuedAt
                state.lastIssuedByMembershipId shouldBe admin.id
                state.matches(AttendanceCode(1_234)) shouldBe true
            }
        }

        `when`("다른 코드로 재발급하면") {
            val state = SessionAttendanceCodeState.issue(
                session = session,
                code = AttendanceCode(1_234),
                issuedBy = admin,
                issuedAt = issuedAt,
            )
            val reissuedAt = issuedAt.plusSeconds(60)
            state.reissue(AttendanceCode(5_678), admin, reissuedAt)

            then("현재값만 교체하고 revision과 마지막 발급 정보를 갱신한다") {
                state.currentCode shouldBe AttendanceCode(5_678)
                state.revision shouldBe 2
                state.firstIssuedAt shouldBe issuedAt
                state.lastIssuedAt shouldBe reissuedAt
                state.lastIssuedByMembershipId shouldBe admin.id
                state.matches(AttendanceCode(1_234)) shouldBe false
            }
        }

        `when`("현재 코드와 같은 값이나 과거 시각으로 재발급하면") {
            val state = SessionAttendanceCodeState.issue(
                session = session,
                code = AttendanceCode(1_234),
                issuedBy = admin,
                issuedAt = issuedAt,
            )

            then("재발급을 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    state.reissue(AttendanceCode(1_234), admin, issuedAt.plusSeconds(1))
                }
                shouldThrow<IllegalArgumentException> {
                    state.reissue(AttendanceCode(5_678), admin, issuedAt.minusSeconds(1))
                }
            }
        }
    }

    given("출석 코드를 발급할 수 없는 조건") {
        val issuedAt = Instant.parse("2026-10-17T04:00:00Z")

        then("팀 세션에는 발급할 수 없다") {
            shouldThrow<IllegalArgumentException> {
                SessionAttendanceCodeState.issue(
                    session = aSession(type = SessionType.TEAM),
                    code = AttendanceCode(1_234),
                    issuedBy = anAdmin(),
                    issuedAt = issuedAt,
                )
            }
        }

        then("다른 기수 운영진이나 일반 플레이어는 발급할 수 없다") {
            shouldThrow<IllegalArgumentException> {
                SessionAttendanceCodeState.issue(
                    session = aSession(),
                    code = AttendanceCode(1_234),
                    issuedBy = anAdmin(cohortId = CohortId(29)),
                    issuedAt = issuedAt,
                )
            }
            shouldThrow<IllegalArgumentException> {
                SessionAttendanceCodeState.issue(
                    session = aSession(),
                    code = AttendanceCode(1_234),
                    issuedBy = aPlayer(),
                    issuedAt = issuedAt,
                )
            }
        }
    }
})

private fun aSession(type: SessionType = SessionType.OFFLINE): CohortSession = CohortSession(
    id = SessionId(10),
    cohortId = CohortId(28),
    name = "정규 세션",
    type = type,
    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
    endsAt = Instant.parse("2026-10-17T08:00:00Z"),
    location = SessionLocation("세션 장소", "https://example.com/location"),
)

private fun anAdmin(cohortId: CohortId = CohortId(28)): Membership = Membership(
    id = MembershipId(20),
    userId = UserId(30),
    cohortId = cohortId,
    joinedAs = MembershipEntryRole.OB,
    status = MembershipStatus.OB,
    isAdmin = true,
    joinedAt = Instant.parse("2026-10-01T00:00:00Z"),
)

private fun aPlayer(): Membership = Membership(
    id = MembershipId(21),
    userId = UserId(31),
    cohortId = CohortId(28),
    joinedAs = MembershipEntryRole.PLAYER,
    status = MembershipStatus.PLAYER,
    joinedAt = Instant.parse("2026-10-01T00:00:00Z"),
)
