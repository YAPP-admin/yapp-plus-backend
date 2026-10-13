package backend.yappplus.user

import java.time.LocalDate

@JvmInline
value class CohortId(val value: Long) {
    init {
        require(value > 0) { "Cohort id must be positive." }
    }
}

data class Cohort(
    val id: CohortId? = null,
    val number: Int,
    val name: String,
    val activityStartedAt: LocalDate,
    val activityEndedAt: LocalDate,
) {
    init {
        require(number > 0) { "Cohort number must be positive." }
        require(name.isNotBlank()) { "Cohort name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) { "Cohort name must be $MAX_NAME_LENGTH characters or fewer." }
        require(!activityEndedAt.isBefore(activityStartedAt)) {
            "Cohort end date must not be before its start date."
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 50
    }
}
