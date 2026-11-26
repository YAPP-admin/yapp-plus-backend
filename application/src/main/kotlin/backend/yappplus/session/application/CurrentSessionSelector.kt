package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.user.GenerationId
import java.time.Instant
import java.time.ZoneId

/** Selects the home session independently of the requesting user's attendance status. */
class CurrentSessionSelector(private val port: CurrentWeekSessionQueryPort) {
    data class Selection(val generationId: GenerationId, val session: GenerationSession?)

    fun select(now: Instant): Selection {
        val today = now.atZone(SESSION_ZONE).toLocalDate()
        val generationIds = port.findActiveGenerationIds(today)
        if (generationIds.size > 1) throw ActiveGenerationConflictException()
        val generationId = generationIds.singleOrNull() ?: throw CurrentGenerationNotFoundException()
        val todayStart = today.atStartOfDay(SESSION_ZONE).toInstant()
        val tomorrowStart = today.plusDays(1).atStartOfDay(SESSION_ZONE).toInstant()
        val todaySessions = port.findActiveSessions(generationId, todayStart, tomorrowStart)
        val session = selectToday(todaySessions.filter { it.startsAt >= todayStart || it.endsAt > now }, now) ?: port.findNextSession(generationId, now)
        return Selection(generationId, session)
    }

    private fun selectToday(sessions: List<GenerationSession>, now: Instant): GenerationSession? {
        val byStartAndId = compareBy<GenerationSession> { it.startsAt }.thenBy { requireNotNull(it.id).value }
        return sessions.filter { !now.isBefore(it.startsAt) && now.isBefore(it.endsAt) }
            .maxWithOrNull(byStartAndId)
            ?: sessions.filter { now.isBefore(it.startsAt) }.minWithOrNull(byStartAndId)
            ?: sessions.filter { !now.isBefore(it.endsAt) }.maxWithOrNull(
                compareBy<GenerationSession> { it.endsAt }.thenBy { it.startsAt }.thenBy { requireNotNull(it.id).value },
            )
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
