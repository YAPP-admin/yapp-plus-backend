package backend.yappplus.user

import java.time.Instant

@JvmInline
value class CohortRosterEntryId(val value: Long) {
    init {
        require(value > 0) { "Cohort roster entry id must be positive." }
    }
}

enum class CohortRosterEntryStatus {
    AVAILABLE,
    MATCHED,
    CANCELLED,
}

class CohortRosterEntry(
    val id: CohortRosterEntryId? = null,
    val cohortId: CohortId,
    val name: String,
    val phoneNumber: PhoneNumber,
    val position: Position? = null,
    val registeredByMembershipId: MembershipId,
    status: CohortRosterEntryStatus = CohortRosterEntryStatus.AVAILABLE,
    matchedAt: Instant? = null,
    cancelledAt: Instant? = null,
) {
    var status: CohortRosterEntryStatus = status
        private set

    var matchedAt: Instant? = matchedAt
        private set

    var cancelledAt: Instant? = cancelledAt
        private set

    init {
        require(name.isNotBlank()) { "Cohort roster name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) { "Cohort roster name must be $MAX_NAME_LENGTH characters or fewer." }
        validateState()
    }

    fun markMatched(matchedAt: Instant) {
        require(status == CohortRosterEntryStatus.AVAILABLE) { "Only an available roster entry can be matched." }
        status = CohortRosterEntryStatus.MATCHED
        this.matchedAt = matchedAt
    }

    fun cancel(cancelledAt: Instant) {
        require(status == CohortRosterEntryStatus.AVAILABLE) { "Only an available roster entry can be cancelled." }
        status = CohortRosterEntryStatus.CANCELLED
        this.cancelledAt = cancelledAt
    }

    private fun validateState() {
        when (status) {
            CohortRosterEntryStatus.AVAILABLE -> require(matchedAt == null && cancelledAt == null)
            CohortRosterEntryStatus.MATCHED -> require(matchedAt != null && cancelledAt == null)
            CohortRosterEntryStatus.CANCELLED -> require(matchedAt == null && cancelledAt != null)
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 100
    }
}
