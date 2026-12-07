package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.Generation
import backend.yappplus.user.GenerationId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class CurrentGenerationSessionsServiceTest : BehaviorSpec({
    given("현재 활동 기수와 정렬된 세션 목록") {
        val generation = Generation(GenerationId(29), 29, "29기", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30))
        val port = FakeCurrentGenerationSessionsPort(
            listOf(generation),
            listOf(
                session(1, SessionType.REGULAR, "2026-10-17T05:00:00Z", SessionLocation("DMC")),
                session(2, SessionType.TEAM, "2026-10-24T14:30:00Z", null),
            ),
        )

        then("기수와 날짜·요일·nullable 장소를 반환한다") {
            val result = service(port).find()
            result.generationId shouldBe 29
            result.generationNumber shouldBe 29
            result.sessions.map { it.sessionId } shouldBe listOf(1L, 2L)
            result.sessions.first().dayOfWeek shouldBe DayOfWeek.SATURDAY
            result.sessions.first().location shouldBe "DMC"
            result.sessions.last().location shouldBe null
            result.sessions.first().endDate shouldBe result.sessions.first().date
            result.sessions.last().date shouldBe LocalDate.of(2026, 10, 24)
            result.sessions.last().endDate shouldBe LocalDate.of(2026, 10, 25)
        }
    }

    given("현재 활동 기수에는 세션이 없는 경우") {
        val generation = Generation(GenerationId(29), 29, "29기", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30))

        then("빈 전체 일정 목록을 반환한다") {
            service(FakeCurrentGenerationSessionsPort(listOf(generation))).find().sessions shouldBe emptyList()
        }
    }

    given("현재 활동 기수가 없거나 중복된 경우") {
        then("없으면 404용 예외를 반환한다") {
            shouldThrow<CurrentGenerationNotFoundException> { service(FakeCurrentGenerationSessionsPort()).find() }
        }

        then("중복이면 충돌 예외를 반환한다") {
            val generations = listOf(1L, 2L).map {
                Generation(GenerationId(it), it.toInt(), "${it}기", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))
            }
            shouldThrow<ActiveGenerationConflictException> {
                service(FakeCurrentGenerationSessionsPort(generations)).find()
            }
        }
    }
})

private class FakeCurrentGenerationSessionsPort(
    private val generations: List<Generation> = emptyList(),
    private val sessions: List<GenerationSession> = emptyList(),
) : CurrentGenerationSessionsQueryPort {
    override fun findActiveGenerations(onDate: LocalDate): List<Generation> = generations
    override fun findActiveSessions(generationId: GenerationId): List<GenerationSession> = sessions
}

private fun service(port: CurrentGenerationSessionsQueryPort) = CurrentGenerationSessionsService(
    port,
    Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC),
)

private fun session(id: Long, type: SessionType, startsAt: String, location: SessionLocation?) = GenerationSession(
    id = SessionId(id),
    generationId = GenerationId(29),
    name = if (type == SessionType.REGULAR) "정규 세션" else "팀 세션",
    type = type,
    startsAt = Instant.parse(startsAt),
    endsAt = Instant.parse(startsAt).plusSeconds(3_600),
    location = location,
)
