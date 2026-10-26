package backend.yappplus.user.application

import backend.yappplus.user.UserId
import java.time.Instant

data class RetainedHistoryEntry(
    val sourceType: String,
    val sourceId: Long,
    val occurredAt: Instant,
    val reason: String,
)

data class RetainedHistoryPage(val items: List<RetainedHistoryEntry>, val nextCursor: String?)

interface RetainedHistoryPort {
    fun exists(userId: UserId): Boolean
    fun find(userId: UserId, offset: Int, limit: Int): List<RetainedHistoryEntry>
}

class RetainedHistoryService(private val port: RetainedHistoryPort) {
    fun find(userId: UserId, cursor: String?, size: Int): RetainedHistoryPage {
        require(size in 1..100) { "size must be between 1 and 100" }
        val offset = cursor?.toIntOrNull()?.takeIf { it >= 0 } ?: if (cursor == null) 0 else throw IllegalArgumentException("Invalid cursor")
        require(offset <= Int.MAX_VALUE - size) { "Invalid cursor" }
        if (!port.exists(userId)) throw RetainedHistoryUserNotFoundException()
        val rows = port.find(userId, offset, size + 1)
        return RetainedHistoryPage(rows.take(size), if (rows.size > size) (offset + size).toString() else null)
    }
}

class RetainedHistoryUserNotFoundException : RuntimeException("User was not found.")
class RetainedHistoryUnavailableException(cause: Throwable) : RuntimeException("Retained history is unavailable.", cause)
