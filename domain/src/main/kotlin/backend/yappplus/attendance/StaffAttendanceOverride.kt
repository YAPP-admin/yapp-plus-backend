package backend.yappplus.attendance

import java.time.Instant

enum class StaffAttendanceSelectionType {
    PRESENT,
    LATE,
    EARLY_LEAVE,
    ABSENT,
    UNDECIDED,
}

enum class StaffAttendancePenaltyCategory {
    REGULAR,
    UNAUTHORIZED,
}

enum class StaffAttendanceDurationBand {
    ONE_HOUR,
    THREE_HOURS,
}

/** A single explicit staff decision. The reason belongs to the decision, not the whole request. */
data class StaffAttendanceSelection(
    val type: StaffAttendanceSelectionType,
    val penaltyCategory: StaffAttendancePenaltyCategory? = null,
    val durationBand: StaffAttendanceDurationBand? = null,
    val reason: String? = null,
) {
    init {
        require(reason == null || reason.length <= MAX_REASON_LENGTH) {
            "Selection reason must be $MAX_REASON_LENGTH characters or fewer."
        }
        when (type) {
            StaffAttendanceSelectionType.PRESENT,
            StaffAttendanceSelectionType.UNDECIDED,
            -> require(penaltyCategory == null && durationBand == null) {
                "Present and undecided selections must not have penalty details."
            }

            StaffAttendanceSelectionType.ABSENT -> require(penaltyCategory != null && durationBand == null) {
                "An absence selection must have a penalty category and no duration band."
            }

            StaffAttendanceSelectionType.LATE,
            StaffAttendanceSelectionType.EARLY_LEAVE,
            -> require(penaltyCategory != null && durationBand != null) {
                "A late or early-leave selection must have a penalty category and duration band."
            }
        }
    }

    fun presence(): AttendancePresenceStatus = when (type) {
        StaffAttendanceSelectionType.PRESENT -> AttendancePresenceStatus.PRESENT
        StaffAttendanceSelectionType.UNDECIDED -> AttendancePresenceStatus.UNDECIDED
        StaffAttendanceSelectionType.ABSENT -> AttendancePresenceStatus.ABSENT
        StaffAttendanceSelectionType.LATE -> when (durationBand) {
            StaffAttendanceDurationBand.ONE_HOUR -> AttendancePresenceStatus.LATE_ONE_HOUR
            StaffAttendanceDurationBand.THREE_HOURS -> AttendancePresenceStatus.LATE_THREE_HOUR
            null -> error("Late selection duration is missing.")
        }
        StaffAttendanceSelectionType.EARLY_LEAVE -> when (durationBand) {
            StaffAttendanceDurationBand.ONE_HOUR -> AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR
            StaffAttendanceDurationBand.THREE_HOURS -> AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR
            null -> error("Early-leave selection duration is missing.")
        }
    }

    fun incident(): AttendanceScoreIncidentType? = when (type) {
        StaffAttendanceSelectionType.LATE -> AttendanceScoreIncidentType.LATE
        StaffAttendanceSelectionType.EARLY_LEAVE -> AttendanceScoreIncidentType.EARLY_LEAVE
        StaffAttendanceSelectionType.ABSENT -> AttendanceScoreIncidentType.ABSENT
        StaffAttendanceSelectionType.PRESENT,
        StaffAttendanceSelectionType.UNDECIDED,
        -> null
    }

    fun deduction(): Int = when (type) {
        StaffAttendanceSelectionType.PRESENT,
        StaffAttendanceSelectionType.UNDECIDED,
        -> 0

        StaffAttendanceSelectionType.ABSENT -> when (penaltyCategory) {
            StaffAttendancePenaltyCategory.REGULAR -> -12
                StaffAttendancePenaltyCategory.UNAUTHORIZED -> -20
            null -> error("Absence penalty category is missing.")
        }

        StaffAttendanceSelectionType.LATE,
        StaffAttendanceSelectionType.EARLY_LEAVE,
        -> when (penaltyCategory to durationBand) {
            StaffAttendancePenaltyCategory.REGULAR to StaffAttendanceDurationBand.ONE_HOUR -> -4
            StaffAttendancePenaltyCategory.REGULAR to StaffAttendanceDurationBand.THREE_HOURS -> -8
            StaffAttendancePenaltyCategory.UNAUTHORIZED to StaffAttendanceDurationBand.ONE_HOUR -> -10
            StaffAttendancePenaltyCategory.UNAUTHORIZED to StaffAttendanceDurationBand.THREE_HOURS -> -14
            else -> error("Attendance selection penalty details are missing.")
        }
    }

    /** Legacy code used by the pre-object API and the existing CSV column. */
    fun legacyCode(): String = when {
        type == StaffAttendanceSelectionType.PRESENT -> "PRESENT"
        type == StaffAttendanceSelectionType.UNDECIDED -> "UNDECIDED"
        type == StaffAttendanceSelectionType.ABSENT && penaltyCategory == StaffAttendancePenaltyCategory.REGULAR -> "ABSENT"
        type == StaffAttendanceSelectionType.ABSENT && penaltyCategory == StaffAttendancePenaltyCategory.UNAUTHORIZED -> "UNEXCUSED_ABSENT"
        type == StaffAttendanceSelectionType.LATE && penaltyCategory == StaffAttendancePenaltyCategory.REGULAR && durationBand == StaffAttendanceDurationBand.ONE_HOUR -> "LATE_ONE_HOUR"
        type == StaffAttendanceSelectionType.LATE && penaltyCategory == StaffAttendancePenaltyCategory.REGULAR && durationBand == StaffAttendanceDurationBand.THREE_HOURS -> "LATE_THREE_HOUR"
        type == StaffAttendanceSelectionType.LATE && penaltyCategory == StaffAttendancePenaltyCategory.UNAUTHORIZED && durationBand == StaffAttendanceDurationBand.ONE_HOUR -> "UNEXCUSED_LATE_ONE_HOUR"
        type == StaffAttendanceSelectionType.LATE && penaltyCategory == StaffAttendancePenaltyCategory.UNAUTHORIZED && durationBand == StaffAttendanceDurationBand.THREE_HOURS -> "UNEXCUSED_LATE_THREE_HOUR"
        type == StaffAttendanceSelectionType.EARLY_LEAVE && penaltyCategory == StaffAttendancePenaltyCategory.REGULAR && durationBand == StaffAttendanceDurationBand.ONE_HOUR -> "EARLY_LEAVE_ONE_HOUR"
        type == StaffAttendanceSelectionType.EARLY_LEAVE && penaltyCategory == StaffAttendancePenaltyCategory.REGULAR && durationBand == StaffAttendanceDurationBand.THREE_HOURS -> "EARLY_LEAVE_THREE_HOUR"
        type == StaffAttendanceSelectionType.EARLY_LEAVE && penaltyCategory == StaffAttendancePenaltyCategory.UNAUTHORIZED && durationBand == StaffAttendanceDurationBand.ONE_HOUR -> "UNEXCUSED_EARLY_LEAVE_ONE_HOUR"
        type == StaffAttendanceSelectionType.EARLY_LEAVE && penaltyCategory == StaffAttendancePenaltyCategory.UNAUTHORIZED && durationBand == StaffAttendanceDurationBand.THREE_HOURS -> "UNEXCUSED_EARLY_LEAVE_THREE_HOUR"
        else -> error("Unsupported attendance selection.")
    }

    companion object {
        // Source-compatible constants for application and integration tests using the old enum API.
        val PRESENT = StaffAttendanceSelection(StaffAttendanceSelectionType.PRESENT)
        val ABSENT = StaffAttendanceSelection(StaffAttendanceSelectionType.ABSENT, StaffAttendancePenaltyCategory.REGULAR)
        val UNEXCUSED_ABSENT = StaffAttendanceSelection(StaffAttendanceSelectionType.ABSENT, StaffAttendancePenaltyCategory.UNAUTHORIZED)
        val LATE_ONE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.LATE, StaffAttendancePenaltyCategory.REGULAR, StaffAttendanceDurationBand.ONE_HOUR)
        val LATE_THREE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.LATE, StaffAttendancePenaltyCategory.REGULAR, StaffAttendanceDurationBand.THREE_HOURS)
        val UNEXCUSED_LATE_ONE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.LATE, StaffAttendancePenaltyCategory.UNAUTHORIZED, StaffAttendanceDurationBand.ONE_HOUR)
        val UNEXCUSED_LATE_THREE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.LATE, StaffAttendancePenaltyCategory.UNAUTHORIZED, StaffAttendanceDurationBand.THREE_HOURS)
        val EARLY_LEAVE_ONE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.EARLY_LEAVE, StaffAttendancePenaltyCategory.REGULAR, StaffAttendanceDurationBand.ONE_HOUR)
        val EARLY_LEAVE_THREE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.EARLY_LEAVE, StaffAttendancePenaltyCategory.REGULAR, StaffAttendanceDurationBand.THREE_HOURS)
        val UNEXCUSED_EARLY_LEAVE_ONE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.EARLY_LEAVE, StaffAttendancePenaltyCategory.UNAUTHORIZED, StaffAttendanceDurationBand.ONE_HOUR)
        val UNEXCUSED_EARLY_LEAVE_THREE_HOUR = StaffAttendanceSelection(StaffAttendanceSelectionType.EARLY_LEAVE, StaffAttendancePenaltyCategory.UNAUTHORIZED, StaffAttendanceDurationBand.THREE_HOURS)

        fun fromLegacyCode(code: String): StaffAttendanceSelection = when (code) {
            "PRESENT" -> PRESENT
            "UNDECIDED" -> StaffAttendanceSelection(StaffAttendanceSelectionType.UNDECIDED)
            "ABSENT" -> ABSENT
            "UNEXCUSED_ABSENT" -> UNEXCUSED_ABSENT
            "LATE_ONE_HOUR" -> LATE_ONE_HOUR
            "LATE_THREE_HOUR" -> LATE_THREE_HOUR
            "UNEXCUSED_LATE_ONE_HOUR" -> UNEXCUSED_LATE_ONE_HOUR
            "UNEXCUSED_LATE_THREE_HOUR" -> UNEXCUSED_LATE_THREE_HOUR
            "EARLY_LEAVE_ONE_HOUR" -> EARLY_LEAVE_ONE_HOUR
            "EARLY_LEAVE_THREE_HOUR" -> EARLY_LEAVE_THREE_HOUR
            "UNEXCUSED_EARLY_LEAVE_ONE_HOUR" -> UNEXCUSED_EARLY_LEAVE_ONE_HOUR
            "UNEXCUSED_EARLY_LEAVE_THREE_HOUR" -> UNEXCUSED_EARLY_LEAVE_THREE_HOUR
            else -> throw IllegalArgumentException("Unknown attendance selection.")
        }

        private const val MAX_REASON_LENGTH = 500
    }
}

data class StaffAttendanceOverride(val selections: Set<StaffAttendanceSelection>, val changedAt: Instant) {
    init {
        require(selections.none { it.type == StaffAttendanceSelectionType.UNDECIDED }) {
            "Use an empty selection list to restore automatic attendance."
        }
        require(selections.size == 1 || selections.map { it.incident() }.toSet() ==
            setOf(AttendanceScoreIncidentType.LATE, AttendanceScoreIncidentType.EARLY_LEAVE) && selections.size == 2) {
            "Select one status, or one late and one early-leave status."
        }
    }

    /** Compatibility alias for code written against the first multi-select implementation. */
    val statuses: Set<StaffAttendanceSelection>
        get() = selections

    val presence: AttendancePresenceStatus
        get() = (selections.firstOrNull { it.incident() == AttendanceScoreIncidentType.LATE } ?: selections.single()).presence()
}
