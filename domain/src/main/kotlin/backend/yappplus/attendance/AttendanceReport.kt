package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.staff.StaffId
import java.time.Instant
import java.time.LocalDate

@JvmInline
value class AttendanceReportId(val value: Long) {
    init {
        require(value > 0) { "Attendance report id must be positive." }
    }
}

enum class AttendanceReportResolutionStatus {
    PENDING,
    LINKED_TO_SESSION,
}

enum class AttendanceReportType {
    ONE_HOUR_LATE,
    THREE_HOUR_LATE,
    LATE,
    EARLY_LEAVE,
    ABSENT,
}

data class AttendanceReportItem(
    val type: AttendanceReportType,
    val reason: String,
) {
    init {
        require(reason.isNotBlank()) { "Attendance report reason must not be blank." }
        require(reason.length <= MAX_REASON_LENGTH) {
            "Attendance report reason must be $MAX_REASON_LENGTH characters or fewer."
        }
    }

    private companion object {
        const val MAX_REASON_LENGTH = 2_000
    }
}

class AttendanceReport(
    val id: AttendanceReportId? = null,
    val generationId: GenerationId,
    val membershipId: MembershipId,
    val reportingWeekStart: LocalDate,
    val items: Set<AttendanceReportItem>,
    val submittedAt: Instant,
    resolutionStatus: AttendanceReportResolutionStatus = AttendanceReportResolutionStatus.PENDING,
    targetSessionId: SessionId? = null,
    resolvedByStaffId: StaffId? = null,
    resolvedAt: Instant? = null,
) {
    var resolutionStatus: AttendanceReportResolutionStatus = resolutionStatus
        private set

    var targetSessionId: SessionId? = targetSessionId
        private set

    var resolvedByStaffId: StaffId? = resolvedByStaffId
        private set

    var resolvedAt: Instant? = resolvedAt
        private set

    init {
        require(items.isNotEmpty()) { "Attendance report must contain at least one item." }
        require(items.map { it.type }.distinct().size == items.size) {
            "Attendance report types must not be duplicated."
        }
        require(
            AttendanceReportType.ABSENT !in items.map { it.type } || items.size == 1,
        ) { "Absence cannot be reported with late or early leave." }
        validateResolution()
    }

    fun linkToSession(
        sessionId: SessionId,
        resolvedByStaffId: StaffId,
        resolvedAt: Instant,
    ) {
        require(resolutionStatus == AttendanceReportResolutionStatus.PENDING) {
            "Only a pending attendance report can be linked to a session."
        }
        require(resolvedAt >= submittedAt) { "Resolution time must not be before submission time." }
        resolutionStatus = AttendanceReportResolutionStatus.LINKED_TO_SESSION
        targetSessionId = sessionId
        this.resolvedByStaffId = resolvedByStaffId
        this.resolvedAt = resolvedAt
    }

    private fun validateResolution() {
        when (resolutionStatus) {
            AttendanceReportResolutionStatus.PENDING -> require(
                targetSessionId == null && resolvedByStaffId == null && resolvedAt == null,
            ) { "A pending attendance report must not have resolution details." }

            AttendanceReportResolutionStatus.LINKED_TO_SESSION -> {
                val currentResolvedAt = resolvedAt
                require(targetSessionId != null && resolvedByStaffId != null && currentResolvedAt != null) {
                    "A resolved attendance report must have resolution details."
                }
                require(currentResolvedAt >= submittedAt) { "Resolution time must not be before submission time." }
            }
        }
    }
}
