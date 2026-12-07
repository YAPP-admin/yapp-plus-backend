package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionType
import backend.yappplus.user.Generation
import backend.yappplus.user.GenerationId
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.math.BigDecimal

data class CurrentGenerationSessionsView(
    val generationId: Long,
    val generationNumber: Int,
    val sessions: List<CurrentGenerationSessionItemView>,
)

data class CurrentGenerationSessionItemView(
    val sessionId: Long,
    val name: String,
    val date: LocalDate,
    val endDate: LocalDate,
    val dayOfWeek: DayOfWeek,
    val location: String?,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
)

fun interface FindCurrentGenerationSessionsUseCase {
    fun find(): CurrentGenerationSessionsView
}

interface CurrentGenerationSessionsQueryPort {
    fun findActiveGenerations(onDate: LocalDate): List<Generation>

    fun findActiveSessions(generationId: GenerationId): List<GenerationSession>
}

class CurrentGenerationSessionsService(
    private val port: CurrentGenerationSessionsQueryPort,
    private val clock: Clock,
) : FindCurrentGenerationSessionsUseCase {
    override fun find(): CurrentGenerationSessionsView {
        val today = clock.instant().atZone(SESSION_ZONE).toLocalDate()
        val generations = port.findActiveGenerations(today)
        if (generations.size > 1) throw ActiveGenerationConflictException()
        val generation = generations.singleOrNull() ?: throw CurrentGenerationNotFoundException()
        val generationId = requireNotNull(generation.id)
        return CurrentGenerationSessionsView(
            generationId = generationId.value,
            generationNumber = generation.number,
            sessions = port.findActiveSessions(generationId).map { session ->
                val startsAt = session.startsAt.atZone(SESSION_ZONE)
                val endsAt = session.endsAt.atZone(SESSION_ZONE)
                CurrentGenerationSessionItemView(
                    sessionId = requireNotNull(session.id).value,
                    name = session.name,
                    date = startsAt.toLocalDate(),
                    endDate = endsAt.toLocalDate(),
                    dayOfWeek = startsAt.dayOfWeek,
                    location = session.location?.name,
                    roadAddress = session.location?.roadAddress,
                    latitude = session.location?.latitude,
                    longitude = session.location?.longitude,
                    detailAddress = session.location?.detailAddress,
                    startTime = startsAt.toLocalTime(),
                    endTime = endsAt.toLocalTime(),
                    type = session.type,
                )
            },
        )
    }

    private companion object {
        val SESSION_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
