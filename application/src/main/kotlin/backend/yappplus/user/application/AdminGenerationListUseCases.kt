package backend.yappplus.user.application

import backend.yappplus.user.Generation
import backend.yappplus.user.GenerationId
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** A Staff account can manage every generation, independently of membership or activity period. */
data class AdminGenerationListItem(
    val generationId: GenerationId,
    val generationNumber: Int,
    val generationName: String,
)

fun interface ListAdminGenerationsUseCase {
    fun list(): List<AdminGenerationListItem>
}

fun interface AdminGenerationListPort {
    /** Returns all generations in generation number/id descending order. */
    fun findAll(): List<AdminGenerationListItem>
}

class AdminGenerationListService(private val port: AdminGenerationListPort) : ListAdminGenerationsUseCase {
    override fun list(): List<AdminGenerationListItem> = port.findAll()
}

class AdminGenerationQueryFailedException(cause: Throwable) : RuntimeException("Generation query failed.", cause)

fun interface AdminGenerationDetailPort {
    fun findById(id: GenerationId): Generation?
}

data class AdminGenerationDetail(val generation: Generation, val current: Boolean)

class GetAdminGenerationDetail(private val port: AdminGenerationDetailPort, private val clock: Clock) {
    fun get(id: GenerationId): AdminGenerationDetail? {
        val generation = port.findById(id) ?: return null
        val today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")))
        return AdminGenerationDetail(generation, today in generation.activityStartedAt..generation.activityEndedAt)
    }
}
