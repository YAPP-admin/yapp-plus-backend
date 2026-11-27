package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate

internal class CurrentSessionSelectorTest : FunSpec({
    val now = Instant.parse("2026-11-25T11:30:00Z")

    test("오늘 진행 중인 세션을 예정·종료 세션보다 먼저 선택한다") {
        val port = SelectionPort(listOf(
            selectionSession(1, "2026-11-25T08:00:00Z", "2026-11-25T09:00:00Z"),
            selectionSession(2, "2026-11-25T11:00:00Z", "2026-11-25T12:00:00Z"),
            selectionSession(3, "2026-11-25T12:00:00Z", "2026-11-25T13:00:00Z"),
        ))
        CurrentSessionSelector(port).select(now).session?.id shouldBe SessionId(2)
    }

    test("오늘 예정 동률은 작은 ID, 시작 정각 진행 동률은 큰 ID를 선택한다") {
        val port = SelectionPort(listOf(
            selectionSession(1, "2026-11-25T12:00:00Z", "2026-11-25T13:00:00Z"),
            selectionSession(2, "2026-11-25T12:00:00Z", "2026-11-25T13:00:00Z"),
        ))
        CurrentSessionSelector(port).select(now).session?.id shouldBe SessionId(1)
        CurrentSessionSelector(port).select(Instant.parse("2026-11-25T12:00:00Z")).session?.id shouldBe SessionId(2)
    }

    test("전날 시작 세션이 진행 중이면 우선 선택하고 끝나면 가장 가까운 미래를 고른다") {
        val port = SelectionPort(listOf(
            selectionSession(1, "2026-11-24T11:00:00Z", "2026-11-25T12:00:00Z"),
            selectionSession(2, "2026-12-05T05:00:00Z", "2026-12-05T09:00:00Z"),
            selectionSession(3, "2026-11-28T05:00:00Z", "2026-11-28T09:00:00Z"),
        ))
        CurrentSessionSelector(port).select(now).session?.id shouldBe SessionId(1)
        CurrentSessionSelector(port).select(Instant.parse("2026-11-25T12:00:00Z")).session?.id shouldBe SessionId(3)
    }

    test("현재 기수가 없거나 복수이면 홈과 같은 예외를 반환한다") {
        shouldThrow<CurrentGenerationNotFoundException> { CurrentSessionSelector(SelectionPort(emptyList(), emptyList())).select(now) }
        shouldThrow<ActiveGenerationConflictException> {
            CurrentSessionSelector(SelectionPort(emptyList(), listOf(GenerationId(33), GenerationId(34)))).select(now)
        }
    }
})

private class SelectionPort(
    private val sessions: List<GenerationSession>,
    private val generationIds: List<GenerationId> = listOf(GenerationId(33)),
) : CurrentWeekSessionQueryPort {
    override fun findActiveGenerationIds(onDate: LocalDate) = generationIds
    override fun findActiveSessions(generationId: GenerationId, startsAtInclusive: Instant, startsAtExclusive: Instant) =
        sessions.filter { (it.startsAt >= startsAtInclusive || it.endsAt > startsAtInclusive) && it.startsAt < startsAtExclusive && it.generationId == generationId }
    override fun findNextSession(generationId: GenerationId, notBefore: Instant) =
        sessions.filter { it.startsAt >= notBefore && it.generationId == generationId }
            .minWithOrNull(compareBy<GenerationSession> { it.startsAt }.thenBy { requireNotNull(it.id).value })
    override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId) =
        error("세션 선택에는 출결 조회가 필요하지 않습니다")
}

private fun selectionSession(id: Long, start: String, end: String) = GenerationSession(
    id = SessionId(id), generationId = GenerationId(33), name = "선택 검증", type = SessionType.TEAM,
    startsAt = Instant.parse(start), endsAt = Instant.parse(end), location = null,
)
