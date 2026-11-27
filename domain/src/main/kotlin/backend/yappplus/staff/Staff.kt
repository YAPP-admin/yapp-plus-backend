package backend.yappplus.staff

@JvmInline
value class StaffId(val value: Long) {
    init {
        require(value > 0) { "Staff id must be positive." }
    }
}

@JvmInline
value class StaffLoginId(val value: String) {
    init {
        require(value.isNotBlank()) { "Staff login id must not be blank." }
        require(value.length <= MAX_LENGTH) { "Staff login id must be $MAX_LENGTH characters or fewer." }
    }

    private companion object {
        const val MAX_LENGTH = 100
    }
}

data class Staff(
    val id: StaffId? = null,
    val loginId: StaffLoginId,
    val displayName: String = DISPLAY_NAME,
) {
    init {
        require(displayName == DISPLAY_NAME) { "Staff display name must be $DISPLAY_NAME." }
    }

    companion object {
        const val DISPLAY_NAME = "얍 운영진"
    }
}
