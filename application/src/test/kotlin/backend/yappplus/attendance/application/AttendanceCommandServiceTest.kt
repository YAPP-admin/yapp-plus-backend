package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.TransactionRunner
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
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AttendanceCommandServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-17T04:00:00Z")
    val fixedClock = Clock.fixed(now, ZoneOffset.UTC)

    given("시작되지 않은 오프라인 세션") {
        val port = FakeAttendanceCommandPort()
        val generator = RecordingCodeGenerator(AttendanceCode(1_234))
        val transactionRunner = RecordingTransactionRunner()
        val service = AttendanceCommandService(port, transactionRunner, generator, fixedClock)

        `when`("운영진이 출석을 시작하면") {
            val result = service.startAttendance(
                StartAttendanceCommand(SESSION_ID, ADMIN_MEMBERSHIP_ID),
            )

            then("코드 상태와 PLAYER 대상 스냅샷을 같은 트랜잭션 흐름에서 만든다") {
                result.code shouldBe AttendanceCode(1_234)
                result.revision shouldBe 1
                result.targetPlayerCount shouldBe 2
                transactionRunner.executionCount shouldBe 1
                port.codeState?.currentCode shouldBe AttendanceCode(1_234)
                port.snapshotCallCount shouldBe 1
                port.calls.shouldContainExactly(
                    "session:update",
                    "code:update",
                    "membership:share",
                    "code:insert",
                    "attendance:snapshot",
                )
            }
        }
    }

    given("이미 시작된 세션") {
        val port = FakeAttendanceCommandPort(codeState = issuedState())
        val generator = RecordingCodeGenerator(AttendanceCode(5_678))
        val service = AttendanceCommandService(port, RecordingTransactionRunner(), generator, fixedClock)

        then("중복 시작을 거부하고 출석 대상 스냅샷을 다시 만들지 않는다") {
            shouldThrow<AttendanceAlreadyStartedException> {
                service.startAttendance(StartAttendanceCommand(SESSION_ID, ADMIN_MEMBERSHIP_ID))
            }
            port.snapshotCallCount shouldBe 0
            generator.exclusions shouldBe emptyList()
        }
    }

    given("진행 중인 출석") {
        val state = issuedState()
        val port = FakeAttendanceCommandPort(codeState = state)
        val generator = RecordingCodeGenerator(AttendanceCode(5_678))
        val service = AttendanceCommandService(port, RecordingTransactionRunner(), generator, fixedClock)

        `when`("운영진이 코드를 재발급하면") {
            val result = service.reissueAttendanceCode(
                ReissueAttendanceCodeCommand(SESSION_ID, ADMIN_MEMBERSHIP_ID),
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
                    "membership:share",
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
            fixedClock,
        )

        `when`("플레이어가 코드를 인증하면") {
            val result = service.verifyAttendanceCode(
                VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234)),
            )

            then("session과 code-state 공유 잠금 뒤 출석 처리한다") {
                result.checkedInAt shouldBe now
                port.checkedInAt shouldBe now
                port.calls.shouldContainExactly(
                    "session:share",
                    "code:share",
                    "attendance:check-in",
                )
            }
        }
    }

    given("잘못된 코드 또는 이미 결정된 출석") {
        then("잘못된 코드 값을 오류 메시지에 노출하지 않고 거부한다") {
            val port = FakeAttendanceCommandPort(codeState = issuedState())
            val service = AttendanceCommandService(
                port,
                RecordingTransactionRunner(),
                RecordingCodeGenerator(AttendanceCode(5_678)),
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
                fixedClock,
            )

            shouldThrow<AttendanceUnavailableException> {
                service.verifyAttendanceCode(
                    VerifyAttendanceCodeCommand(SESSION_ID, PLAYER_MEMBERSHIP_ID, AttendanceCode(1_234)),
                )
            }
        }
    }
})

private val SESSION_ID = SessionId(10)
private val COHORT_ID = CohortId(28)
private val ADMIN_MEMBERSHIP_ID = MembershipId(20)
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
) : AttendanceCommandPort {
    val calls = mutableListOf<String>()
    var snapshotCallCount: Int = 0
    var updatedExpectedRevision: Long? = null
    var checkedInAt: Instant? = null

    override fun findSessionForUpdate(sessionId: SessionId): CohortSession? {
        calls += "session:update"
        return session()
    }

    override fun findSessionForShare(sessionId: SessionId): CohortSession? {
        calls += "session:share"
        return session()
    }

    override fun findMembershipForShare(membershipId: MembershipId): Membership? {
        calls += "membership:share"
        return admin()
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

    override fun createPlayerAttendanceSnapshot(session: CohortSession): Int {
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
}

private fun session(): CohortSession = CohortSession(
    id = SESSION_ID,
    cohortId = COHORT_ID,
    name = "정규 세션",
    type = SessionType.OFFLINE,
    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
    endsAt = Instant.parse("2026-10-17T08:00:00Z"),
    location = SessionLocation("세션 장소", "https://example.com/location"),
)

private fun admin(): Membership = Membership(
    id = ADMIN_MEMBERSHIP_ID,
    userId = UserId(30),
    cohortId = COHORT_ID,
    joinedAs = MembershipEntryRole.OB,
    status = MembershipStatus.OB,
    isAdmin = true,
    joinedAt = Instant.parse("2026-10-01T00:00:00Z"),
)

private fun issuedState(): SessionAttendanceCodeState = SessionAttendanceCodeState(
    sessionId = SESSION_ID,
    cohortId = COHORT_ID,
    currentCode = AttendanceCode(1_234),
    revision = 1,
    firstIssuedAt = ISSUED_AT,
    lastIssuedAt = ISSUED_AT,
    lastIssuedByMembershipId = ADMIN_MEMBERSHIP_ID,
)
