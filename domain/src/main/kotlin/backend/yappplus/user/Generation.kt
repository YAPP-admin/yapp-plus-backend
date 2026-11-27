package backend.yappplus.user

import java.time.LocalDate

@JvmInline
value class GenerationId(val value: Long) {
    init {
        require(value > 0) { "Generation id must be positive." }
    }
}

data class Generation(
    val id: GenerationId? = null,
    val number: Int,
    val name: String,
    val activityStartedAt: LocalDate,
    val activityEndedAt: LocalDate,
) {
    init {
        require(number > 0) { "Generation number must be positive." }
        require(name.isNotBlank()) { "Generation name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) { "Generation name must be $MAX_NAME_LENGTH characters or fewer." }
        require(!activityEndedAt.isBefore(activityStartedAt)) {
            "Generation end date must not be before its start date."
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 50
    }
}
