package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import java.time.Instant
import java.time.LocalDate

@JvmInline
value class AttendanceReportId(val value: Long) {
    init {
        require(value > 0) { "Attendance report id must be positive." }
    }
}

enum class AttendanceReportAssignmentStatus {
    PENDING_ASSIGNMENT,
    ASSIGNED,
}

enum class AttendanceReportType {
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
    assignmentStatus: AttendanceReportAssignmentStatus = AttendanceReportAssignmentStatus.PENDING_ASSIGNMENT,
    targetSessionId: SessionId? = null,
    assignedByUserId: UserId? = null,
    assignedAt: Instant? = null,
) {
    var assignmentStatus: AttendanceReportAssignmentStatus = assignmentStatus
        private set

    var targetSessionId: SessionId? = targetSessionId
        private set

    var assignedByUserId: UserId? = assignedByUserId
        private set

    var assignedAt: Instant? = assignedAt
        private set

    init {
        require(items.isNotEmpty()) { "Attendance report must contain at least one item." }
        require(items.map { it.type }.distinct().size == items.size) {
            "Attendance report types must not be duplicated."
        }
        require(
            AttendanceReportType.ABSENT !in items.map { it.type } || items.size == 1,
        ) { "Absence cannot be reported with late or early leave." }
        validateAssignment()
    }

    fun assignTo(
        sessionId: SessionId,
        assignedByUserId: UserId,
        assignedAt: Instant,
    ) {
        require(assignmentStatus == AttendanceReportAssignmentStatus.PENDING_ASSIGNMENT) {
            "Only a pending attendance report can be assigned."
        }
        require(assignedAt >= submittedAt) { "Assignment time must not be before submission time." }
        assignmentStatus = AttendanceReportAssignmentStatus.ASSIGNED
        targetSessionId = sessionId
        this.assignedByUserId = assignedByUserId
        this.assignedAt = assignedAt
    }

    private fun validateAssignment() {
        when (assignmentStatus) {
            AttendanceReportAssignmentStatus.PENDING_ASSIGNMENT -> require(
                targetSessionId == null && assignedByUserId == null && assignedAt == null,
            ) { "A pending attendance report must not have assignment details." }

            AttendanceReportAssignmentStatus.ASSIGNED -> {
                val currentAssignedAt = assignedAt
                require(targetSessionId != null && assignedByUserId != null && currentAssignedAt != null) {
                    "An assigned attendance report must have assignment details."
                }
                require(currentAssignedAt >= submittedAt) { "Assignment time must not be before submission time." }
            }
        }
    }
}
