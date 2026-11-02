package backend.yappplus.user.application

import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterEntryStatus
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Position
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

class InvalidGenerationRosterListRequestException : RuntimeException("Invalid generation roster list request")
class GenerationRosterQueryFailedException(cause: Throwable) : RuntimeException("Generation roster query failed", cause)

data class GenerationRosterListItem(
    val rosterEntryId: Long,
    val name: String,
    val phoneNumber: String,
    val generationId: Long,
    val position: Position?,
    val role: GenerationRosterRole?,
    val status: GenerationRosterEntryStatus = GenerationRosterEntryStatus.AVAILABLE,
)

data class GenerationRosterListPage(
    val items: List<GenerationRosterListItem>,
    val nextCursor: String?,
)

data class GenerationRosterListCursor(
    val generationId: Long,
    val createdAt: Instant,
    val rosterEntryId: Long,
)

data class GenerationRosterListRecord(
    val item: GenerationRosterListItem,
    val createdAt: Instant,
)

fun interface GenerationRosterListPort {
    /** Returns up to [limit] AVAILABLE records in created_at/id descending order. */
    fun findAvailable(generationId: GenerationId, cursor: GenerationRosterListCursor?, limit: Int): List<GenerationRosterListRecord>
}

fun interface ListGenerationRosterUseCase {
    fun list(generationId: Long, cursor: String?): GenerationRosterListPage
}

class GenerationRosterListService(private val port: GenerationRosterListPort) : ListGenerationRosterUseCase {
    override fun list(generationId: Long, cursor: String?): GenerationRosterListPage {
        if (generationId <= 0) throw InvalidGenerationRosterListRequestException()
        val decoded = cursor?.let { decodeCursor(it, generationId) }
        val records = port.findAvailable(GenerationId(generationId), decoded, PAGE_SIZE + 1)
        val items = records.take(PAGE_SIZE)
        return GenerationRosterListPage(
            items = items.map { it.item },
            nextCursor = if (records.size > PAGE_SIZE) items.last().let { encodeCursor(generationId, it.createdAt, it.item.rosterEntryId) } else null,
        )
    }

    private fun encodeCursor(generationId: Long, createdAt: Instant, id: Long): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            "v1|$generationId|${createdAt.epochSecond}|${createdAt.nano}|$id".toByteArray(StandardCharsets.UTF_8),
        )

    private fun decodeCursor(value: String, generationId: Long): GenerationRosterListCursor {
        if (value.isBlank() || value.length > MAX_CURSOR_LENGTH || value.any(Char::isWhitespace)) {
            throw InvalidGenerationRosterListRequestException()
        }
        return runCatching {
            val parts = String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split('|')
            require(parts.size == 5 && parts[0] == "v1")
            val cursorGenerationId = parts[1].toLong()
            val epochSecond = parts[2].toLong()
            val nano = parts[3].toLong()
            val id = parts[4].toLong()
            require(cursorGenerationId == generationId && id > 0 && nano in 0..999_999_999 && nano % 1_000 == 0L)
            val createdAt = Instant.ofEpochSecond(epochSecond, nano)
            require(createdAt >= MIN_POSTGRES_INSTANT && createdAt <= MAX_POSTGRES_INSTANT)
            GenerationRosterListCursor(cursorGenerationId, createdAt, id)
        }.getOrElse { throw InvalidGenerationRosterListRequestException() }
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val MAX_CURSOR_LENGTH = 200
        val MIN_POSTGRES_INSTANT: Instant = Instant.parse("0001-01-01T00:00:00Z")
        val MAX_POSTGRES_INSTANT: Instant = Instant.parse("9999-12-31T23:59:59.999999Z")
    }
}
