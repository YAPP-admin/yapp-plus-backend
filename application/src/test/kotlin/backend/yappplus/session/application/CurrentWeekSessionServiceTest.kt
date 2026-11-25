package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class CurrentWeekSessionServiceTest : BehaviorSpec({
    val userId = UserId(7)

    given("정규 또는 팀 유형으로 저장된 현재 세션") {
        SessionType.entries.forEach { type ->
            then("저장된 $type 유형을 그대로 반환한다") {
                val port = FakeCurrentWeekSessionPort(
                    generationIds = listOf(GenerationId(33)),
                    sessions = listOf(sessionOn("2026-10-24T05:00:00Z", type = type)),
                )
                serviceAt("2026-10-24T04:50:00Z", port).find(userId).session?.type shouldBe type
            }
        }
    }

    given("종료 시각에 초가 포함된 정규 또는 팀 세션") {
        SessionType.entries.forEach { type ->
            then("$type 종료 시각을 한국 시간으로 변환하고 초를 보존한다") {
                val port = FakeCurrentWeekSessionPort(
                    generationIds = listOf(GenerationId(33)),
                    sessions = listOf(sessionOn("2026-10-24T05:00:00Z", "2026-10-24T09:45:30Z", type)),
                )
                serviceAt("2026-10-24T04:50:00Z", port).find(userId).session?.endTime shouldBe
                    java.time.LocalTime.of(18, 45, 30)
            }
        }
    }

    given("현재 활동 기수가 없는 일요일") {
        val service = serviceAt("2026-10-18T00:00:00Z", FakeCurrentWeekSessionPort())

        then("현재 기수 없음 예외를 반환한다") {
            shouldThrow<CurrentGenerationNotFoundException> { service.find(userId) }
        }
    }

    given("현재 활동 기수가 둘 이상인 데이터") {
        val port = FakeCurrentWeekSessionPort(
            generationIds = listOf(GenerationId(33), GenerationId(34)),
        )

        then("임의 기수를 선택하지 않고 충돌을 반환한다") {
            shouldThrow<ActiveGenerationConflictException> {
                serviceAt("2026-10-18T00:00:00Z", port).find(userId)
            }
        }
    }

    given("현재 활동 기수의 이번 주 세션이 없는 경우") {
        val port = FakeCurrentWeekSessionPort(generationIds = listOf(GenerationId(33)))

        then("세션을 null로 반환한다") {
            serviceAt("2026-10-21T00:00:00Z", port).find(userId).session shouldBe null
        }
    }

    given("현재 활동 기수의 토요일 세션이 둘 이상인 데이터") {
        val session = sessionOn("2026-10-24T05:00:00Z")
        val port = FakeCurrentWeekSessionPort(
            generationIds = listOf(GenerationId(33)),
            sessions = listOf(session, session.copy(id = SessionId(2))),
        )

        then("임의 세션을 선택하지 않고 충돌을 반환한다") {
            shouldThrow<CurrentWeekSessionConflictException> {
                serviceAt("2026-10-21T00:00:00Z", port).find(userId)
            }
        }
    }

    given("현재 기수 PLAYER가 아닌 인증 사용자") {
        listOf(null, MembershipStatus.OB, MembershipStatus.COMPLETED_MEMBER, MembershipStatus.DEFERRED, MembershipStatus.WITHDRAWN).forEach { status ->
            then("Membership 상태가 $status 이면 세션은 보되 출석 자격 없음으로 반환한다") {
                val result = serviceAt(
                    "2026-10-24T04:50:00Z",
                    FakeCurrentWeekSessionPort(
                        generationIds = listOf(GenerationId(33)),
                        sessions = listOf(sessionOn("2026-10-24T05:00:00Z")),
                        membershipStatus = status,
                        checkedIn = true,
                    ),
                ).find(userId)

                result.session?.attendanceStatus shouldBe CurrentWeekAttendanceStatus.NOT_ELIGIBLE
            }
        }
    }

    given("현재 기수 PLAYER의 출석 가능 시간 경계") {
        val session = sessionOn("2026-10-24T05:00:00Z", "2026-10-24T09:00:00Z")
        val port = FakeCurrentWeekSessionPort(
            generationIds = listOf(GenerationId(33)),
            sessions = listOf(session),
            membershipStatus = MembershipStatus.PLAYER,
        )
        mapOf(
            "2026-10-24T04:39:59Z" to CurrentWeekAttendanceStatus.NOT_OPEN,
            "2026-10-24T04:40:00Z" to CurrentWeekAttendanceStatus.AVAILABLE,
            "2026-10-24T08:59:59Z" to CurrentWeekAttendanceStatus.AVAILABLE,
            "2026-10-24T09:00:00Z" to CurrentWeekAttendanceStatus.NOT_OPEN,
        ).forEach { (now, expected) ->
            then("서버 시각 $now 에 $expected 상태를 반환한다") {
                serviceAt(now, port).find(userId).session?.attendanceStatus shouldBe expected
            }
        }
    }

    given("TEAM 세션도 공통 출석 시간창을 표시할 때") {
        val session = sessionOn("2026-10-24T05:00:00Z", "2026-10-24T09:00:00Z", type = SessionType.TEAM)
        val port = FakeCurrentWeekSessionPort(generationIds = listOf(GenerationId(33)),
            sessions = listOf(session), membershipStatus = MembershipStatus.PLAYER)
        mapOf(
            "2026-10-24T04:39:59Z" to CurrentWeekAttendanceStatus.NOT_OPEN,
            "2026-10-24T04:40:00Z" to CurrentWeekAttendanceStatus.AVAILABLE,
            "2026-10-24T08:59:59Z" to CurrentWeekAttendanceStatus.AVAILABLE,
            "2026-10-24T09:00:00Z" to CurrentWeekAttendanceStatus.NOT_OPEN,
        ).forEach { (now, expected) ->
            then("TEAM 서버 시각 $now 에 $expected 상태를 반환한다") {
                serviceAt(now, port).find(userId).session?.attendanceStatus shouldBe expected
            }
        }
    }

    given("현재 PLAYER에게 본인 세션의 체크인 기록이 있으면") {
        listOf("2026-10-24T04:00:00Z", "2026-10-24T04:40:00Z", "2026-10-24T06:00:00Z",
            "2026-10-24T09:00:00Z", "2026-10-24T12:00:00Z").forEach { now ->
            then("$now 에도 시간창보다 CHECKED_IN을 우선한다") {
                val port = FakeCurrentWeekSessionPort(
                    generationIds = listOf(GenerationId(33)), sessions = listOf(sessionOn("2026-10-24T05:00:00Z")),
                    membershipStatus = MembershipStatus.PLAYER, checkedIn = true,
                )
                serviceAt(now, port).find(userId).session?.attendanceStatus shouldBe CurrentWeekAttendanceStatus.CHECKED_IN
                port.lastAttendanceQuery shouldBe Triple(userId, GenerationId(33), SessionId(1))
            }
        }
    }

    given("TEAM의 현재 체크인 기록이 운영진 승인 등으로 생성되면") {
        then("팀 사진 자체가 아닌 현재 체크인 여부로 완료 상태를 반환한다") {
            val port = FakeCurrentWeekSessionPort(
                generationIds = listOf(GenerationId(33)), sessions = listOf(sessionOn("2026-10-24T05:00:00Z", type = SessionType.TEAM)),
                membershipStatus = MembershipStatus.PLAYER, checkedIn = true,
            )
            serviceAt("2026-10-24T06:00:00Z", port).find(userId).session?.attendanceStatus shouldBe CurrentWeekAttendanceStatus.CHECKED_IN
        }
    }

    given("TEAM의 본인 선택 사진이 심사 중이면") {
        listOf("2026-10-24T04:00:00Z", "2026-10-24T06:00:00Z", "2026-10-24T09:00:00Z", "2026-10-24T12:00:00Z")
            .forEach { now ->
                then("$now 에 시간창보다 PENDING_APPROVAL을 우선한다") {
                    val port = FakeCurrentWeekSessionPort(
                        generationIds = listOf(GenerationId(33)), sessions = listOf(sessionOn("2026-10-24T05:00:00Z", type = SessionType.TEAM)),
                        membershipStatus = MembershipStatus.PLAYER, pendingTeamApproval = true,
                    )
                    serviceAt(now, port).find(userId).session?.attendanceStatus shouldBe CurrentWeekAttendanceStatus.PENDING_APPROVAL
                }
            }
        listOf(null to CurrentWeekAttendanceStatus.NOT_ELIGIBLE, MembershipStatus.PLAYER to CurrentWeekAttendanceStatus.CHECKED_IN)
            .forEach { (membership, expected) ->
                then("자격 $membership 과 완료 기록이 있으면 $expected 를 심사 대기보다 우선한다") {
                    val port = FakeCurrentWeekSessionPort(
                        generationIds = listOf(GenerationId(33)), sessions = listOf(sessionOn("2026-10-24T05:00:00Z", type = SessionType.TEAM)),
                        membershipStatus = membership, checkedIn = true, pendingTeamApproval = true,
                    )
                    serviceAt("2026-10-24T06:00:00Z", port).find(userId).session?.attendanceStatus shouldBe expected
                }
            }
    }

    given("REGULAR에 대기 flag가 전달되더라도") {
        mapOf("2026-10-24T04:00:00Z" to CurrentWeekAttendanceStatus.NOT_OPEN,
            "2026-10-24T06:00:00Z" to CurrentWeekAttendanceStatus.AVAILABLE).forEach { (now, expected) ->
            then("$now 에 TEAM 심사 상태를 반환하지 않고 $expected 를 반환한다") {
                val port = FakeCurrentWeekSessionPort(
                    generationIds = listOf(GenerationId(33)), sessions = listOf(sessionOn("2026-10-24T05:00:00Z")),
                    membershipStatus = MembershipStatus.PLAYER, pendingTeamApproval = true,
                )
                serviceAt(now, port).find(userId).session?.attendanceStatus shouldBe expected
            }
        }
    }

    given("현재 기수 PLAYER의 TEAM 세션") {
        val port = FakeCurrentWeekSessionPort(
            generationIds = listOf(GenerationId(33)),
            sessions = listOf(sessionOn("2026-10-24T05:00:00Z", type = SessionType.TEAM)),
            membershipStatus = MembershipStatus.PLAYER,
        )

        then("장소는 null이고 동일한 시간 정책으로 출석 가능 상태를 반환한다") {
            val session = serviceAt("2026-10-24T04:50:00Z", port).find(userId).session
            session?.location shouldBe null
            session?.attendanceStatus shouldBe CurrentWeekAttendanceStatus.AVAILABLE
        }
    }

    given("UTC 금요일이지만 KST 토요일인 시각") {
        val port = FakeCurrentWeekSessionPort(
            generationIds = listOf(GenerationId(33)),
            sessions = listOf(sessionOn("2026-10-24T05:00:00Z")),
            membershipStatus = MembershipStatus.PLAYER,
        )

        then("KST 당일 토요일을 이번 주 종료일로 사용한다") {
            val result = serviceAt("2026-10-23T15:30:00Z", port).find(userId)
            result.weekStartDate shouldBe LocalDate.of(2026, 10, 18)
            result.weekEndDate shouldBe LocalDate.of(2026, 10, 24)
            port.lastRange shouldBe (
                Instant.parse("2026-10-23T15:00:00Z") to Instant.parse("2026-10-24T15:00:00Z")
            )
        }
    }
})

private class FakeCurrentWeekSessionPort(
    private val generationIds: List<GenerationId> = emptyList(),
    private val sessions: List<GenerationSession> = emptyList(),
    private val membershipStatus: MembershipStatus? = null,
    private val checkedIn: Boolean = false,
    private val pendingTeamApproval: Boolean = false,
) : CurrentWeekSessionQueryPort {
    var lastRange: Pair<Instant, Instant>? = null
    var lastAttendanceQuery: Triple<UserId, GenerationId, SessionId>? = null

    override fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId> = generationIds

    override fun findActiveSessions(
        generationId: GenerationId,
        startsAtInclusive: Instant,
        startsAtExclusive: Instant,
    ): List<GenerationSession> {
        lastRange = startsAtInclusive to startsAtExclusive
        return sessions
    }

    override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId): CurrentWeekAttendanceSnapshot {
        lastAttendanceQuery = Triple(userId, generationId, sessionId)
        return CurrentWeekAttendanceSnapshot(membershipStatus, checkedIn, pendingTeamApproval)
    }
}

private fun serviceAt(now: String, port: CurrentWeekSessionQueryPort): CurrentWeekSessionService =
    CurrentWeekSessionService(port, Clock.fixed(Instant.parse(now), ZoneOffset.UTC))

private fun sessionOn(
    startsAt: String,
    endsAt: String = "2026-10-24T09:00:00Z",
    type: SessionType = SessionType.REGULAR,
): GenerationSession = GenerationSession(
    id = SessionId(1),
    generationId = GenerationId(33),
    name = "유저 플로우 리뷰",
    type = type,
    startsAt = Instant.parse(startsAt),
    endsAt = Instant.parse(endsAt),
    location = if (type == SessionType.REGULAR) SessionLocation("DMC 첨단산업센터") else null,
)
