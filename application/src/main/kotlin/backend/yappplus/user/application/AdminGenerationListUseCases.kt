package backend.yappplus.user.application

import backend.yappplus.user.GenerationId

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
