package backend.yappplus.impromptu.application

import backend.yappplus.user.Position
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

data class AdminImpromptuHost(
    val id: Long,
    val name: String?,
    val position: Position?,
    val generationNumber: Int?,
)

data class AdminImpromptuParticipant(val name: String?, val joinedAt: Instant, val isHost: Boolean)

data class AdminImpromptuDetail(
    val id: Long,
    val title: String,
    val body: String,
    val closed: Boolean,
    val capacity: Int,
    val host: AdminImpromptuHost,
    val startsDate: LocalDate,
    val startsTime: LocalTime?,
    val openChatUrl: String?,
    val adminHiddenAt: Instant?,
    val adminHiddenReason: String?,
    val hostIneligible: Boolean,
    val participants: List<AdminImpromptuParticipant>,
)

fun interface AdminImpromptuDetailPort {
    fun findAdminDetail(id: Long, now: Instant): AdminImpromptuDetail?
}

class ReadAdminImpromptuDetail(private val port: AdminImpromptuDetailPort, private val clock: Clock) {
    fun read(id: Long): AdminImpromptuDetail =
        port.findAdminDetail(id, clock.instant()) ?: throw ImpromptuNotFoundException()
}
