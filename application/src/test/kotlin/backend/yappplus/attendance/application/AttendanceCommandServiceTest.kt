package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.AttendanceEventWritePort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.staff.StaffId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AttendanceCommandServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-17T04:00:00Z")
    val fixedClock = Clock.fixed(now, ZoneOffset.UTC)
    val events = object : AttendanceEventWritePort {
        override fun codeCheckIn(sessionId: SessionId, membershipId: MembershipId, checkedInAt: Instant,
                                 status: backend.yappplus.attendance.AttendancePresenceStatus, appUser: Boolean) = Unit
    }

    given("시작되지 않은 정규 세션") {
        val port = FakeAttendanceCommandPort()
        val generator = RecordingCodeGenerator(AttendanceCode(1_234))
        val transactionRunner = RecordingTransactionRunner()
        val service = AttendanceCommandService(port, transactionRunner, generator, events, fixedClock)

        `when`("운영진이 출석을 시작하면") {
            val result = service.startAttendance(
                StartAttendanceCommand(SESSION_ID, STAFF_ID),
            )

            then("코드 상태와 플레이어 대상 스냅샷을 같은 트랜잭션 흐름에서 만든다") {
                result.code shouldBe AttendanceCode(1_234)
                result.revision shouldBe 1
                result.targetPlayerCount shouldBe 2
                transactionRunner.executionCount shouldBe 1
                port.codeState?.currentCode shouldBe AttendanceCode(1_234)
                port.snapshotCallCount shouldBe 1
                port.calls.shouldContainExactly(
                    "session:update",
                    "code:update",
                    "code:insert",
                    "attendance:snapshot",
                )
            }
        }
    }

    given("이미 시작된 세션") {
        val port = FakeAttendanceCommandPort(codeState = issuedState())
        val generator = RecordingCodeGenerator(AttendanceCode(5_678))
        val service = AttendanceCommandService(port, RecordingTransactionRunner(), generator, events, fixedClock)

        then("중복 시작을 거부하고 출석 대상 스냅샷을 다시 만들지 않는다") {
            shouldThrow<AttendanceAlreadyStartedException> {
                service.startAttendance(StartAttendanceCommand(SESSION_ID, STAFF_ID))
            }
            port.snapshotCallCount shouldBe 0
            generator.exclusions shouldBe emptyList()
        }
    }

    given("진행 중인 출석") {
        val state = issuedState()
        val port = FakeAttendanceCommandPort(codeState = state)
        val generator = RecordingCodeGenerator(AttendanceCode(5_678))
        val service = AttendanceCommandService(port, RecordingTransactionRunner(), generator, events, fixedClock)

        `when`("운영진이 코드를 재발급하면") {
            val result = service.reissueAttendanceCode(
                ReissueAttendanceCodeCommand(SESSION_ID, STAFF_ID),
            )

            then("현재 코드를 제외해 생성하고 출석 대상은 다시 만들지 않는다") {
                result.code shouldBe AttendanceCode(5_678)
                result.revision shouldBe 2
                generator.exclusions shouldBe listOf(AttendanceCode(1_234))
                port.snapshotCallCount shouldBe 0
                port.updatedExpectedRevision shouldBe 1
                port.calls.shouldContainExactly(
                    "session:update",
                    "code:update",
                    "code:save",
                )
            }
        }
    }

    given("올바른 현재 코드와 미정 출석") {
        val port = FakeAttendanceCommandPort(codeState = issuedState())
        val service = AttendanceCommandService(
            port,
            RecordingTransactionRunner(),
            RecordingCodeGenerator(AttendanceCode(5_678)),
            events,
            fixedClock,
        )

        `when`("플레이어가 코드를 인증하면") {
            val result = service.verifyAttendanceCode(
                VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234)),
            )

            then("세션을 배타 잠금하고 서버 시각으로 출석 처리한다") {
                result.checkedInAt shouldBe now
                port.checkedInAt shouldBe now
                port.calls.shouldContainExactly(
                    "session:update",
                    "clock:now",
                    "code:share",
                    "attendance:check-in",
                )
            }
        }
    }

    given("현재 REGULAR 세션을 앱 사용자가 코드로 인증할 때") {
        mapOf(
            "2026-10-17T04:39:59Z" to false,
            "2026-10-17T04:40:00Z" to true,
            "2026-10-17T07:59:59Z" to true,
            "2026-10-17T08:00:00Z" to false,
        ).forEach { (time, allowed) ->
            then("서버 시각 $time 에 시간창 허용 여부 $allowed 를 적용한다") {
                val port = FakeAttendanceCommandPort(codeState = issuedState(), currentTime = Instant.parse(time))
                val service = AttendanceCommandService(port, RecordingTransactionRunner(),
                    RecordingCodeGenerator(AttendanceCode(5_678)), events, fixedClock)
                val command = VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234), UserId(1))
                if (allowed) {
                    service.verifyAttendanceCode(command).checkedInAt shouldBe Instant.parse(time)
                } else {
                    shouldThrow<AttendanceVerificationWindowClosedException> { service.verifyAttendanceCode(command) }
                    port.checkedInAt shouldBe null
                }
            }
        }
        then("legacy 호출은 기존처럼 사용자 시간창을 적용하지 않는다") {
            val port = FakeAttendanceCommandPort(codeState = issuedState())
            val service = AttendanceCommandService(port, RecordingTransactionRunner(),
                RecordingCodeGenerator(AttendanceCode(5_678)), events, fixedClock)
            service.verifyAttendanceCode(VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234)))
                .checkedInAt shouldBe Instant.parse("2026-10-17T04:00:00Z")
        }
    }

    given("잘못된 코드 또는 이미 결정된 출석") {
        then("잘못된 코드 값을 오류 메시지에 노출하지 않고 거부한다") {
            val port = FakeAttendanceCommandPort(codeState = issuedState())
            val service = AttendanceCommandService(
                port,
                RecordingTransactionRunner(),
                RecordingCodeGenerator(AttendanceCode(5_678)),
                events,
                fixedClock,
            )

            val error = shouldThrow<InvalidAttendanceCodeException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(9_999)),
                )
            }
            error.message?.contains("9999") shouldBe false
            port.checkedInAt shouldBe null
        }

        then("조건부 출석 갱신이 실패하면 출석 불가로 처리한다") {
            val port = FakeAttendanceCommandPort(codeState = issuedState(), checkInSucceeds = false)
            val service = AttendanceCommandService(
                port,
                RecordingTransactionRunner(),
                RecordingCodeGenerator(AttendanceCode(5_678)),
                events,
                fixedClock,
            )

            shouldThrow<AttendanceUnavailableException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234)),
                )
            }
        }
    }

    given("TEAM 세션은 사진으로 출석할 때") {
        val port = FakeAttendanceCommandPort(sessionType = SessionType.TEAM)
        val service = AttendanceCommandService(port, RecordingTransactionRunner(),
            RecordingCodeGenerator(AttendanceCode(5_678)), events, fixedClock)
        then("출석 코드 발급을 거절하고 코드 상태를 만들지 않는다") {
            shouldThrow<AttendanceCodeNotSupportedException> {
                service.startAttendance(StartAttendanceCommand(SESSION_ID, STAFF_ID))
            }
            port.codeState shouldBe null
            port.snapshotCallCount shouldBe 0
        }
    }
})

private val SESSION_ID = SessionId(10)
private val GENERATION_ID = GenerationId(28)
private val STAFF_ID = StaffId(30)
private val PLAYER_MEMBERSHIP_ID = MembershipId(21)
private val ISSUED_AT: Instant = Instant.parse("2026-10-17T03:00:00Z")

private class RecordingTransactionRunner : TransactionRunner {
    var executionCount: Int = 0

    override fun <T : Any> required(block: () -> T): T {
        executionCount += 1
        return block()
    }
}

private class RecordingCodeGenerator(
    private val generatedCode: AttendanceCode,
) : AttendanceCodeGenerator {
    val exclusions = mutableListOf<AttendanceCode?>()

    override fun generate(excluding: AttendanceCode?): AttendanceCode {
        exclusions += excluding
        return generatedCode
    }
}

private class FakeAttendanceCommandPort(
    var codeState: SessionAttendanceCodeState? = null,
    private val checkInSucceeds: Boolean = true,
    private val sessionType: SessionType = SessionType.REGULAR,
    private val currentTime: Instant = Instant.parse("2026-10-17T04:00:00Z"),
) : AttendanceCommandPort {
    override fun currentInstant(): Instant {
        calls += "clock:now"
        return currentTime
    }
    val calls = mutableListOf<String>()
    var snapshotCallCount: Int = 0
    var updatedExpectedRevision: Long? = null
    var checkedInAt: Instant? = null

    override fun findSessionForUpdate(sessionId: SessionId): GenerationSession? {
        calls += "session:update"
        return session(sessionType)
    }

    override fun findSessionForShare(sessionId: SessionId): GenerationSession? {
        calls += "session:share"
        return session(sessionType)
    }

    override fun findCodeStateForUpdate(sessionId: SessionId): SessionAttendanceCodeState? {
        calls += "code:update"
        return codeState
    }

    override fun findCodeStateForShare(sessionId: SessionId): SessionAttendanceCodeState? {
        calls += "code:share"
        return codeState
    }

    override fun insertCodeState(state: SessionAttendanceCodeState) {
        calls += "code:insert"
        codeState = state
    }

    override fun updateCodeState(state: SessionAttendanceCodeState, expectedRevision: Long): Boolean {
        calls += "code:save"
        updatedExpectedRevision = expectedRevision
        codeState = state
        return true
    }

    override fun createPlayerAttendanceSnapshot(session: GenerationSession): Int {
        calls += "attendance:snapshot"
        snapshotCallCount += 1
        return 2
    }

    override fun checkInIfUndecided(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
    ): Boolean {
        calls += "attendance:check-in"
        if (checkInSucceeds) {
            this.checkedInAt = checkedInAt
        }
        return checkInSucceeds
    }

    override fun findPlayerMembershipId(sessionId: SessionId, userId: UserId): MembershipId? = PLAYER_MEMBERSHIP_ID
}

private fun session(type: SessionType = SessionType.REGULAR): GenerationSession = GenerationSession(
    id = SESSION_ID,
    generationId = GENERATION_ID,
    name = "정규 세션",
    type = type,
    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
    endsAt = Instant.parse("2026-10-17T08:00:00Z"),
    location = if (type == SessionType.REGULAR) SessionLocation("세션 장소", "https://example.com/location") else null,
)

private fun issuedState(): SessionAttendanceCodeState = SessionAttendanceCodeState(
    sessionId = SESSION_ID,
    generationId = GENERATION_ID,
    currentCode = AttendanceCode(1_234),
    revision = 1,
    firstIssuedAt = ISSUED_AT,
    lastIssuedAt = ISSUED_AT,
    lastIssuedByStaffId = STAFF_ID,
)
