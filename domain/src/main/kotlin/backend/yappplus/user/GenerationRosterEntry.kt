package backend.yappplus.user

import backend.yappplus.staff.StaffId
import java.time.Instant

@JvmInline
value class GenerationRosterEntryId(val value: Long) {
    init {
        require(value > 0) { "Generation roster entry id must be positive." }
    }
}

enum class GenerationRosterEntryStatus {
    AVAILABLE,
    MATCHED,
    CANCELLED,
}

class GenerationRosterEntry(
    val id: GenerationRosterEntryId? = null,
    val generationId: GenerationId,
    val name: String,
    val phoneNumber: PhoneNumber,
    val position: Position? = null,
    val registeredByStaffId: StaffId,
    status: GenerationRosterEntryStatus = GenerationRosterEntryStatus.AVAILABLE,
    matchedAt: Instant? = null,
    cancelledAt: Instant? = null,
) {
    var status: GenerationRosterEntryStatus = status
        private set

    var matchedAt: Instant? = matchedAt
        private set

    var cancelledAt: Instant? = cancelledAt
        private set

    init {
        require(name.isNotBlank()) { "Generation roster name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) { "Generation roster name must be $MAX_NAME_LENGTH characters or fewer." }
        validateState()
    }

    fun markMatched(matchedAt: Instant) {
        require(status == GenerationRosterEntryStatus.AVAILABLE) { "Only an available roster entry can be matched." }
        status = GenerationRosterEntryStatus.MATCHED
        this.matchedAt = matchedAt
    }

    fun cancel(cancelledAt: Instant) {
        require(status == GenerationRosterEntryStatus.AVAILABLE) { "Only an available roster entry can be cancelled." }
        status = GenerationRosterEntryStatus.CANCELLED
        this.cancelledAt = cancelledAt
    }

    private fun validateState() {
        when (status) {
            GenerationRosterEntryStatus.AVAILABLE -> require(matchedAt == null && cancelledAt == null)
            GenerationRosterEntryStatus.MATCHED -> require(matchedAt != null && cancelledAt == null)
            GenerationRosterEntryStatus.CANCELLED -> require(matchedAt == null && cancelledAt != null)
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 100
    }
}
