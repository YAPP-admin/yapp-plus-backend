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

class HomeSessionConfigurationTest : FunSpec({
    fun runner() = ApplicationContextRunner().withUserConfiguration(SessionConfiguration::class.java)
        .withBean(SessionManagementPort::class.java, { mock(SessionManagementPort::class.java) })
        .withBean(SessionTransactionRunner::class.java, { mock(SessionTransactionRunner::class.java) })
        .withBean(CurrentGenerationSessionsQueryPort::class.java, { mock(CurrentGenerationSessionsQueryPort::class.java) })
        .withBean(CurrentWeekSessionQueryPort::class.java, { ConfigHomePort() })
        .withBean(Clock::class.java, { Clock.fixed(Instant.parse("2026-11-25T11:30:00Z"), ZoneOffset.UTC) })
    test("dev·prod·local 모두 같은 오늘 세션을 선택하고 과거 QA 설정을 읽지 않는다") {
        listOf("dev", "prod", "local").forEach { environment ->
            listOf("99999", "-1", "invalid").forEach { legacyId ->
                runner().withPropertyValues("ENVIRONMENT=$environment", "DEV_QA_CURRENT_WEEK_SESSION_ID=$legacyId").run { context ->
                    context.getBean(CurrentWeekSessionService::class.java).find(UserId(1)).session?.sessionId shouldBe 7L
                }
            }
        }
    }
    test("추가 환경변수 없이 오늘 세션을 선택한다") {
        runner().run { it.getBean(CurrentWeekSessionService::class.java).find(UserId(1)).session?.sessionId shouldBe 7L }
    }

})

private class ConfigHomePort : CurrentWeekSessionQueryPort {
    override fun findActiveGenerationIds(onDate: LocalDate) = listOf(GenerationId(6))
    override fun findActiveSessions(generationId: GenerationId, startsAtInclusive: Instant, startsAtExclusive: Instant): List<GenerationSession> =
        listOf(GenerationSession(SessionId(7), GenerationId(6), "QA", SessionType.TEAM, Instant.parse("2026-11-25T11:00:00Z"), Instant.parse("2026-11-25T12:00:00Z"), null),
            GenerationSession(SessionId(1), GenerationId(6), "토요일", SessionType.TEAM, Instant.parse("2026-11-28T05:00:00Z"), Instant.parse("2026-11-28T09:00:00Z"), null))
            .filter { it.startsAt >= startsAtInclusive && it.startsAt < startsAtExclusive }
    override fun findNextSession(generationId: GenerationId, notBefore: Instant): GenerationSession? = null
    override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId) = CurrentWeekAttendanceSnapshot(MembershipStatus.PLAYER, false)
}
