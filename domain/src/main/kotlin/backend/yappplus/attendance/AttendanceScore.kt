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
) {
    init {
        require(endsAt.isAfter(startsAt)) { "Session end must be after start." }
    }
}

/** The same policy is used for the live estimate and the persisted closing score. */
object AttendanceScore {
    fun delta(input: AttendanceScoreInput): Int? {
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
