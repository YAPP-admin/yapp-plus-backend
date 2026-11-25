package backend.yappplus.config

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.*
import backend.yappplus.user.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.mockito.Mockito.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.*

class SessionQaOverrideConfigurationTest : FunSpec({
    fun runner() = ApplicationContextRunner().withUserConfiguration(SessionConfiguration::class.java)
        .withBean(SessionManagementPort::class.java, { mock(SessionManagementPort::class.java) })
        .withBean(SessionTransactionRunner::class.java, { mock(SessionTransactionRunner::class.java) })
        .withBean(CurrentGenerationSessionsQueryPort::class.java, { mock(CurrentGenerationSessionsQueryPort::class.java) })
        .withBean(CurrentWeekSessionQueryPort::class.java, { ConfigQaPort() })
        .withBean(Clock::class.java, { Clock.fixed(Instant.parse("2026-11-25T11:30:00Z"), ZoneOffset.UTC) })
    test("dev의 양수 지정만 활성화하고 prod와 local은 무시한다") {
        listOf("dev" to 7L, "prod" to 1L, "local" to 1L).forEach { (environment, expected) ->
            runner().withPropertyValues("ENVIRONMENT=$environment", "DEV_QA_CURRENT_WEEK_SESSION_ID=7").run { context ->
                context.getBean(CurrentWeekSessionService::class.java).find(UserId(1)).session?.sessionId shouldBe expected
            }
        }
    }
    test("기본과 0은 비활성이며 음수는 구성 오류로 거절한다") {
        runner().run { it.getBean(CurrentWeekSessionService::class.java).find(UserId(1)).session?.sessionId shouldBe 1L }
        runner().withPropertyValues("ENVIRONMENT=dev", "DEV_QA_CURRENT_WEEK_SESSION_ID=0").run {
            it.getBean(CurrentWeekSessionService::class.java).find(UserId(1)).session?.sessionId shouldBe 1L
        }
        runner().withPropertyValues("ENVIRONMENT=dev", "DEV_QA_CURRENT_WEEK_SESSION_ID=-1").run { (it.startupFailure != null) shouldBe true }
    }
})

private class ConfigQaPort : CurrentWeekSessionQueryPort {
    override fun findActiveGenerationIds(onDate: LocalDate) = listOf(GenerationId(6))
    override fun findActiveSessions(generationId: GenerationId, startsAtInclusive: Instant, startsAtExclusive: Instant): List<GenerationSession> =
        listOf(GenerationSession(SessionId(7), GenerationId(6), "QA", SessionType.TEAM, Instant.parse("2026-11-25T11:00:00Z"), Instant.parse("2026-11-25T12:00:00Z"), null),
            GenerationSession(SessionId(1), GenerationId(6), "토요일", SessionType.TEAM, Instant.parse("2026-11-28T05:00:00Z"), Instant.parse("2026-11-28T09:00:00Z"), null))
            .filter { it.startsAt >= startsAtInclusive && it.startsAt < startsAtExclusive }
    override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId) = CurrentWeekAttendanceSnapshot(MembershipStatus.PLAYER, false)
}
