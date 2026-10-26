package backend.yappplus.attendance

import java.time.Duration
import java.time.Instant

/** A report is eligible only when it preceded the actual event recorded by the server. */
data class AttendanceReportTimes(
    val late: Instant? = null,
    val earlyLeave: Instant? = null,
    val absent: Instant? = null,
)

data class AttendanceScoreInput(
    val startsAt: Instant,
    val endsAt: Instant,
    val status: AttendancePresenceStatus,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
    val reports: AttendanceReportTimes = AttendanceReportTimes(),
    val closed: Boolean = false,
    val staffOverrideStatus: AttendancePresenceStatus? = null,
) {
    init {
        require(endsAt.isAfter(startsAt)) { "Session end must be after start." }
    }
}

enum class AttendanceDisplayStatus {
    UNDECIDED, PRESENT, LATE, EARLY_LEAVE, LATE_AND_EARLY_LEAVE, ABSENT, EXCUSED_ABSENCE,
}

/** The same policy is used for the live estimate and the persisted closing score. */
object AttendanceScore {
    fun delta(input: AttendanceScoreInput): Int? {
        input.staffOverrideStatus?.let { override ->
            return when (override) {
                AttendancePresenceStatus.PRESENT, AttendancePresenceStatus.EXCUSED_ABSENCE -> 0
                AttendancePresenceStatus.ABSENT -> absence(input)
                AttendancePresenceStatus.UNDECIDED -> null
                AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR -> {
                    val checkedInAt = input.checkedInAt ?: return null
                    incident(
                        Duration.between(input.startsAt, checkedInAt).coerceIn(ONE_MINUTE, THREE_HOURS),
                        input.reports.late?.isBefore(checkedInAt) == true,
                    )
                }
                AttendancePresenceStatus.EARLY_LEAVE -> {
                    val earlyLeaveAt = input.earlyLeaveAt ?: return null
                    incident(
                        Duration.between(earlyLeaveAt, input.endsAt).coerceIn(ONE_MINUTE, THREE_HOURS),
                        input.reports.earlyLeave?.isBefore(earlyLeaveAt) == true,
                    )
                }
            }
        }
        if (input.status == AttendancePresenceStatus.EXCUSED_ABSENCE) return 0
        if (input.status == AttendancePresenceStatus.ABSENT || (input.closed && input.status == AttendancePresenceStatus.UNDECIDED)) {
            return absence(input)
        }
        if (input.status == AttendancePresenceStatus.UNDECIDED) return null
        if (input.status == AttendancePresenceStatus.EARLY_LEAVE && input.earlyLeaveAt == null) return null

        val checkedInAt = input.checkedInAt ?: return null
        val late = Duration.between(input.startsAt, checkedInAt)
        val earlyLeave = input.earlyLeaveAt?.let { Duration.between(it, input.endsAt) }
        if (late > THREE_HOURS || (earlyLeave != null && earlyLeave > THREE_HOURS)) return absence(input)

        val lateReported = input.reports.late?.isBefore(checkedInAt) == true
        val earlyReported = input.earlyLeaveAt?.let { leftAt -> input.reports.earlyLeave?.isBefore(leftAt) == true } ?: false
        return incident(late, lateReported) + (earlyLeave?.let { incident(it, earlyReported) } ?: 0)
    }

    fun displayStatus(input: AttendanceScoreInput): AttendanceDisplayStatus {
        input.staffOverrideStatus?.let { override ->
            return when (override) {
                AttendancePresenceStatus.UNDECIDED -> AttendanceDisplayStatus.UNDECIDED
                AttendancePresenceStatus.PRESENT -> if (
                    input.checkedInAt?.let { Duration.between(input.startsAt, it) >= ONE_MINUTE } == true &&
                    input.earlyLeaveAt?.let { Duration.between(it, input.endsAt) >= ONE_MINUTE } == true
                ) {
                    AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
                } else AttendanceDisplayStatus.PRESENT
                AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR -> AttendanceDisplayStatus.LATE
                AttendancePresenceStatus.EARLY_LEAVE -> AttendanceDisplayStatus.EARLY_LEAVE
                AttendancePresenceStatus.ABSENT -> AttendanceDisplayStatus.ABSENT
                AttendancePresenceStatus.EXCUSED_ABSENCE -> AttendanceDisplayStatus.EXCUSED_ABSENCE
            }
        }
        if (input.status == AttendancePresenceStatus.EXCUSED_ABSENCE) return AttendanceDisplayStatus.EXCUSED_ABSENCE
        if (input.status == AttendancePresenceStatus.ABSENT || (input.closed && input.status == AttendancePresenceStatus.UNDECIDED)) return AttendanceDisplayStatus.ABSENT
        if (input.status == AttendancePresenceStatus.UNDECIDED) return AttendanceDisplayStatus.UNDECIDED
        val late = input.checkedInAt?.let { Duration.between(input.startsAt, it) }
        val early = input.earlyLeaveAt?.let { Duration.between(it, input.endsAt) }
        if (late != null && late > THREE_HOURS || early != null && early > THREE_HOURS) return AttendanceDisplayStatus.ABSENT
        val isLate = if (late == null) input.status in setOf(AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR) else late >= ONE_MINUTE
        val isEarly = if (early == null) input.status == AttendancePresenceStatus.EARLY_LEAVE else early >= ONE_MINUTE
        return when {
            isLate && isEarly -> AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
            isLate -> AttendanceDisplayStatus.LATE
            isEarly -> AttendanceDisplayStatus.EARLY_LEAVE
            else -> AttendanceDisplayStatus.PRESENT
        }
    }

    private fun absence(input: AttendanceScoreInput): Int =
        if (input.reports.absent?.let { !it.isAfter(input.startsAt.minus(Duration.ofHours(48))) } == true) -12 else -20

    private fun incident(duration: Duration, reported: Boolean): Int = when {
        duration < ONE_MINUTE -> 0
        duration <= ONE_HOUR -> if (reported) -4 else -10
        duration <= THREE_HOURS -> if (reported) -8 else -14
        else -> error("Absence duration must be handled before incident scoring.")
    }

    private val ONE_MINUTE = Duration.ofMinutes(1)
    private val ONE_HOUR = Duration.ofHours(1)
    private val THREE_HOURS = Duration.ofHours(3)
}
