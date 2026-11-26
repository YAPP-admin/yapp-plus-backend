package backend.yappplus.attendance

import java.time.Duration
import java.time.Instant

/** Reports precede the actual event; selected Staff policy without an actual event uses the session start. */
data class AttendanceReportTimes(
    val late: Instant? = null,
    val earlyLeave: Instant? = null,
    val absent: Instant? = null,
)

enum class AttendanceScorePolicyVersion(val value: Int) {
    LEGACY(1), STAFF_SELECTED_STATUS(2), STAFF_TIMED_SELECTION(3),
}

data class AttendanceScoreInput(
    val startsAt: Instant,
    val endsAt: Instant,
    val status: AttendancePresenceStatus,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
    val reports: AttendanceReportTimes = AttendanceReportTimes(),
    val closed: Boolean = false,
    val staffOverrideStatus: AttendancePresenceStatus? = null,
    val staffOverridePolicyVersion: AttendanceScorePolicyVersion = AttendanceScorePolicyVersion.LEGACY,
    val timedStaffSelection: TimedStaffAttendanceSelection? = null,
) {
    init {
        require(endsAt.isAfter(startsAt)) { "Session end must be after start." }
    }
}

data class AttendanceScoreResult(
    val delta: Int?,
    val attendanceCount: Int,
    val lateCount: Int,
    val absentCount: Int,
    val earlyLeaveCount: Int,
)

enum class AttendanceScoreIncidentType { LATE, EARLY_LEAVE, ABSENT }

data class AttendanceScoreIncident(val type: AttendanceScoreIncidentType, val delta: Int) {
    init { require(delta < 0) { "A score incident must deduct points." } }
}

data class AttendanceScoreEvaluation(
    val result: AttendanceScoreResult,
    val incidents: List<AttendanceScoreIncident>,
) {
    init { require(result.delta == null && incidents.isEmpty() || result.delta == incidents.sumOf { it.delta }) }
}

enum class AttendanceDisplayStatus {
    UNDECIDED, PRESENT, LATE, EARLY_LEAVE, LATE_AND_EARLY_LEAVE, ABSENT, EXCUSED_ABSENCE,
}

/** The same policy is used for the live estimate and the persisted closing score. */
object AttendanceScore {
    fun delta(input: AttendanceScoreInput): Int? = result(input).delta

    fun result(input: AttendanceScoreInput): AttendanceScoreResult = evaluate(input).result

    fun evaluate(input: AttendanceScoreInput): AttendanceScoreEvaluation {
        input.timedStaffSelection?.let { return evaluateTimedStaffSelection(input, it) }
        if (input.staffOverrideStatus != null && input.staffOverridePolicyVersion == AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS) {
            return evaluateSelectedStaffStatus(input)
        }
        val status = input.staffOverrideStatus ?: input.status
        if (status == AttendancePresenceStatus.EXCUSED_ABSENCE) return evaluated(0, 1, 0, 0, 0)
        if (status == AttendancePresenceStatus.ABSENT || (input.closed && status == AttendancePresenceStatus.UNDECIDED)) {
            val delta = absence(input)
            return evaluated(delta, 0, 0, 1, 0, listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.ABSENT, delta)))
        }
        if (status == AttendancePresenceStatus.UNDECIDED) return evaluated(null, 0, 0, 0, 0)
        if (input.staffOverrideStatus == AttendancePresenceStatus.PRESENT) return evaluated(0, 1, 0, 0, 0)
        if (status in EARLY_LEAVE_STATUSES && input.earlyLeaveAt == null) return evaluated(null, 0, 0, 0, 0)

        val checkedInAt = input.checkedInAt ?: return evaluated(null, 0, 0, 0, 0)
        val late = Duration.between(input.startsAt, checkedInAt)
        val earlyLeave = input.earlyLeaveAt?.let { Duration.between(it, input.endsAt) }
        if (input.staffOverrideStatus == null && (late > THREE_HOURS || (earlyLeave != null && earlyLeave > THREE_HOURS))) {
            val delta = absence(input)
            return evaluated(delta, 0, 0, 1, 0, listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.ABSENT, delta)))
        }

        val lateReported = input.reports.late?.isBefore(checkedInAt) == true
        val earlyReported = input.earlyLeaveAt?.let { leftAt -> input.reports.earlyLeave?.isBefore(leftAt) == true } ?: false
        val lateIncident = late >= ONE_MINUTE ||
            (input.staffOverrideStatus != null && status in setOf(AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR))
        val earlyIncident = (earlyLeave != null && earlyLeave >= ONE_MINUTE) ||
            input.staffOverrideStatus in EARLY_LEAVE_STATUSES
        val lateForScore = if (input.staffOverrideStatus in setOf(AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR)) {
            late.coerceIn(ONE_MINUTE, THREE_HOURS)
        } else late.coerceAtMost(THREE_HOURS)
        val earlyForScore = earlyLeave?.let {
            when (input.staffOverrideStatus) {
                AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR -> ONE_HOUR
                AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR -> THREE_HOURS
                AttendancePresenceStatus.EARLY_LEAVE -> it.coerceIn(ONE_MINUTE, THREE_HOURS)
                else -> it.coerceAtMost(THREE_HOURS)
            }
        }
        val lateDelta = incident(lateForScore, lateReported)
        val earlyDelta = earlyForScore?.let { incident(it, earlyReported) } ?: 0
        val incidents = buildList {
            if (lateDelta < 0) add(AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, lateDelta))
            if (earlyDelta < 0) add(AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, earlyDelta))
        }
        return evaluated(
            lateDelta + earlyDelta,
            1,
            if (lateIncident) 1 else 0,
            0,
            if (earlyIncident) 1 else 0,
            incidents,
        )
    }

    private fun evaluateTimedStaffSelection(
        input: AttendanceScoreInput,
        selection: TimedStaffAttendanceSelection,
    ): AttendanceScoreEvaluation {
        val statuses = selection.statuses
        if (StaffAttendanceSelection.ABSENT in statuses ||
            (input.closed && StaffAttendanceSelection.UNDECIDED in statuses)
        ) return selectedAbsence(input)
        if (StaffAttendanceSelection.UNDECIDED in statuses) return evaluated(null, 0, 0, 0, 0)

        val late = if (StaffAttendanceSelection.LATE in statuses) {
            Duration.between(input.startsAt, selection.changedAt)
        } else Duration.ZERO
        val early = if (StaffAttendanceSelection.EARLY_LEAVE in statuses) {
            Duration.between(selection.changedAt, input.endsAt)
        } else Duration.ZERO
        if (late > THREE_HOURS || early > THREE_HOURS) return selectedAbsence(input)

        val lateDelta = incident(late, input.reports.late?.isBefore(selection.changedAt) == true)
        val earlyDelta = incident(early, input.reports.earlyLeave?.isBefore(selection.changedAt) == true)
        val incidents = buildList {
            if (lateDelta < 0) add(AttendanceScoreIncident(AttendanceScoreIncidentType.LATE, lateDelta))
            if (earlyDelta < 0) add(AttendanceScoreIncident(AttendanceScoreIncidentType.EARLY_LEAVE, earlyDelta))
        }
        return evaluated(lateDelta + earlyDelta, 1, if (lateDelta < 0) 1 else 0, 0, if (earlyDelta < 0) 1 else 0, incidents)
    }

    private fun evaluateSelectedStaffStatus(input: AttendanceScoreInput): AttendanceScoreEvaluation = when (val status = requireNotNull(input.staffOverrideStatus)) {
        AttendancePresenceStatus.PRESENT, AttendancePresenceStatus.EXCUSED_ABSENCE -> evaluated(0, 1, 0, 0, 0)
        AttendancePresenceStatus.UNDECIDED -> if (input.closed) selectedAbsence(input) else evaluated(null, 0, 0, 0, 0)
        AttendancePresenceStatus.ABSENT -> selectedAbsence(input)
        else -> {
            val late = status == AttendancePresenceStatus.LATE_ONE_HOUR || status == AttendancePresenceStatus.LATE_THREE_HOUR
            val actual = if (late) input.checkedInAt else input.earlyLeaveAt
            val report = if (late) input.reports.late else input.reports.earlyLeave
            val reported = report?.isBefore(actual ?: input.startsAt) == true
            val duration = when (status) {
                AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR -> ONE_HOUR
                AttendancePresenceStatus.LATE_THREE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR -> THREE_HOURS
                AttendancePresenceStatus.EARLY_LEAVE -> actual?.let { Duration.between(it, input.endsAt).coerceIn(ONE_MINUTE, THREE_HOURS) } ?: ONE_HOUR
                else -> error("Unsupported selected attendance status.")
            }
            val delta = incident(duration, reported)
            evaluated(delta, 1, if (late) 1 else 0, 0, if (late) 0 else 1,
                listOf(AttendanceScoreIncident(if (late) AttendanceScoreIncidentType.LATE else AttendanceScoreIncidentType.EARLY_LEAVE, delta)))
        }
    }

    private fun selectedAbsence(input: AttendanceScoreInput): AttendanceScoreEvaluation {
        val delta = absence(input)
        return evaluated(delta, 0, 0, 1, 0, listOf(AttendanceScoreIncident(AttendanceScoreIncidentType.ABSENT, delta)))
    }

    private fun evaluated(delta: Int?, attendance: Int, late: Int, absent: Int, earlyLeave: Int,
                          incidents: List<AttendanceScoreIncident> = emptyList()): AttendanceScoreEvaluation =
        AttendanceScoreEvaluation(AttendanceScoreResult(delta, attendance, late, absent, earlyLeave), incidents)

    fun displayStatus(input: AttendanceScoreInput): AttendanceDisplayStatus {
        input.timedStaffSelection?.let { selection ->
            val result = evaluateTimedStaffSelection(input, selection).result
            return when {
                result.delta == null -> AttendanceDisplayStatus.UNDECIDED
                result.absentCount == 1 -> AttendanceDisplayStatus.ABSENT
                StaffAttendanceSelection.EXCUSED_ABSENCE in selection.statuses -> AttendanceDisplayStatus.EXCUSED_ABSENCE
                result.lateCount == 1 && result.earlyLeaveCount == 1 -> AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
                result.lateCount == 1 -> AttendanceDisplayStatus.LATE
                result.earlyLeaveCount == 1 -> AttendanceDisplayStatus.EARLY_LEAVE
                else -> AttendanceDisplayStatus.PRESENT
            }
        }
        input.staffOverrideStatus?.let { override ->
            return when (override) {
                AttendancePresenceStatus.UNDECIDED -> AttendanceDisplayStatus.UNDECIDED
                AttendancePresenceStatus.PRESENT -> AttendanceDisplayStatus.PRESENT
                AttendancePresenceStatus.LATE_ONE_HOUR, AttendancePresenceStatus.LATE_THREE_HOUR -> AttendanceDisplayStatus.LATE
                AttendancePresenceStatus.EARLY_LEAVE,
                AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR,
                AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR -> AttendanceDisplayStatus.EARLY_LEAVE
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
        val isEarly = if (early == null) input.status in EARLY_LEAVE_STATUSES else early >= ONE_MINUTE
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

    private val EARLY_LEAVE_STATUSES = setOf(
        AttendancePresenceStatus.EARLY_LEAVE,
        AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR,
        AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR,
    )
    private val ONE_MINUTE = Duration.ofMinutes(1)
    private val ONE_HOUR = Duration.ofHours(1)
    private val THREE_HOURS = Duration.ofHours(3)
}
