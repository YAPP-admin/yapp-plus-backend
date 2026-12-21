package backend.yappplus.attendance.application

import backend.yappplus.session.SessionType
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.SessionPersistenceException
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import java.time.Clock
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

data class TeamPhotoProgress(
    val teamId: Long,
    val teamName: String,
    val approved: Boolean,
    val uploaderPosition: Position?,
)

data class CurrentWeekTeamPhotoProgress(
    val sessionId: Long,
    val sessionName: String,
    val teams: List<TeamPhotoProgress>,
)

fun interface TeamPhotoProgressQueryPort {
    fun findTeams(sessionId: Long, viewer: UserId): List<TeamPhotoProgress>
}

class TeamPhotoProgressNotEligibleException :
    AttendanceApplicationException("PLAYER or STAFF membership in the session generation is required.")

class CurrentWeekTeamPhotoProgressService(
    private val sessions: CurrentWeekSessionQueryPort,
    private val progress: TeamPhotoProgressQueryPort,
    private val clock: Clock,
) {
    fun find(viewer: UserId): CurrentWeekTeamPhotoProgress = try {
        val now = clock.instant()
        val today = now.atZone(SESSION_ZONE).toLocalDate()
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val weekStartAt = weekStart.atStartOfDay(SESSION_ZONE).toInstant()
        val weekEndAt = weekStart.plusWeeks(1).atStartOfDay(SESSION_ZONE).toInstant()

        val generationIds = sessions.findActiveGenerationIds(today)
        if (generationIds.size > 1) throw ActiveGenerationConflictException()
        val generationId = generationIds.singleOrNull() ?: throw TeamPhotoNotFoundException()
        val candidates = sessions.findActiveSessions(generationId, weekStartAt, weekEndAt)
            .filter { it.type == SessionType.TEAM && it.startsAt >= weekStartAt && it.startsAt <= now }
        val selected = candidates.filter { it.endsAt > now }
            .maxWithOrNull(compareBy({ it.startsAt }, { requireNotNull(it.id).value }))
            ?: candidates.maxWithOrNull(compareBy({ it.endsAt }, { it.startsAt }, { requireNotNull(it.id).value }))
            ?: throw TeamPhotoNotFoundException()

        val sessionId = requireNotNull(selected.id).value
        CurrentWeekTeamPhotoProgress(sessionId, selected.name, progress.findTeams(sessionId, viewer))
    } catch (failure: SessionPersistenceException) {
        throw AttendancePersistenceException(failure)
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
