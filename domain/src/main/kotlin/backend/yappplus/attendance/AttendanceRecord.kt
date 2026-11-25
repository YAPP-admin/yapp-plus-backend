package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.staff.StaffId
import java.time.Instant

@JvmInline
value class AttendanceRecordId(val value: Long) {
    init {
        require(value > 0) { "Attendance record id must be positive." }
    }
}

enum class AttendancePresenceStatus {
    UNDECIDED,
    PRESENT,
    LATE_ONE_HOUR,
    LATE_THREE_HOUR,
    EARLY_LEAVE,
    EARLY_LEAVE_ONE_HOUR,
    EARLY_LEAVE_THREE_HOUR,
    ABSENT,
    EXCUSED_ABSENCE,
}

enum class AttendanceVerificationMethod {
    CODE,
    STAFF,
    TEAM,
}

enum class AttendanceIncidentType {
    LATE,
    EARLY_LEAVE,
}

data class AttendanceIncident(
    val type: AttendanceIncidentType,
    val occurredAt: Instant,
)

class AttendanceRecord(
    val id: AttendanceRecordId? = null,
    val generationId: GenerationId,
    val sessionId: SessionId,
    val membershipId: MembershipId,
    presenceStatus: AttendancePresenceStatus = AttendancePresenceStatus.UNDECIDED,
    checkedInAt: Instant? = null,
    verificationMethod: AttendanceVerificationMethod? = null,
    incidents: Set<AttendanceIncident> = emptySet(),
    excusedAbsenceReason: String? = null,
    excusedByStaffId: StaffId? = null,
    excusedAt: Instant? = null,
) {
    var presenceStatus: AttendancePresenceStatus = presenceStatus
        private set

    var checkedInAt: Instant? = checkedInAt
        private set

    var verificationMethod: AttendanceVerificationMethod? = verificationMethod
        private set

    var excusedAbsenceReason: String? = excusedAbsenceReason
        private set

    var excusedByStaffId: StaffId? = excusedByStaffId
        private set

    var excusedAt: Instant? = excusedAt
        private set

    private val mutableIncidents = incidents.associateByTo(linkedMapOf()) { it.type }
    val incidents: Set<AttendanceIncident>
        get() = mutableIncidents.values.toSet()

    init {
        validateState()
    }

    fun checkIn(checkedInAt: Instant, verificationMethod: AttendanceVerificationMethod) {
        require(presenceStatus == AttendancePresenceStatus.UNDECIDED) {
            "Only undecided attendance can be checked in."
        }
        presenceStatus = AttendancePresenceStatus.PRESENT
        this.checkedInAt = checkedInAt
        this.verificationMethod = verificationMethod
    }

    fun markAbsent() {
        require(presenceStatus == AttendancePresenceStatus.UNDECIDED) {
            "Only undecided attendance can be marked absent."
        }
        presenceStatus = AttendancePresenceStatus.ABSENT
    }

    fun markExcusedAbsence(reason: String, excusedByStaffId: StaffId, excusedAt: Instant) {
        require(presenceStatus == AttendancePresenceStatus.UNDECIDED) {
            "Only undecided attendance can be marked as an excused absence."
        }
        require(reason.isNotBlank()) { "Excused absence reason must not be blank." }
        require(reason.length <= MAX_EXCUSED_ABSENCE_REASON_LENGTH) {
            "Excused absence reason must be $MAX_EXCUSED_ABSENCE_REASON_LENGTH characters or fewer."
        }
        presenceStatus = AttendancePresenceStatus.EXCUSED_ABSENCE
        excusedAbsenceReason = reason
        this.excusedByStaffId = excusedByStaffId
        this.excusedAt = excusedAt
    }

    fun recordLate(occurredAt: Instant) {
        recordIncident(AttendanceIncidentType.LATE, occurredAt)
    }

    fun recordEarlyLeave(occurredAt: Instant) {
        recordIncident(AttendanceIncidentType.EARLY_LEAVE, occurredAt)
    }

    fun removeIncident(type: AttendanceIncidentType) {
        mutableIncidents.remove(type)
    }

    private fun recordIncident(type: AttendanceIncidentType, occurredAt: Instant) {
        require(presenceStatus == AttendancePresenceStatus.PRESENT) {
            "Attendance incidents can be recorded only for present members."
        }
        require(type !in mutableIncidents) { "The same attendance incident cannot be recorded twice." }
        mutableIncidents[type] = AttendanceIncident(type, occurredAt)
    }

    private fun validateState() {
        when (presenceStatus) {
            AttendancePresenceStatus.PRESENT,
            AttendancePresenceStatus.LATE_ONE_HOUR,
            AttendancePresenceStatus.LATE_THREE_HOUR,
            AttendancePresenceStatus.EARLY_LEAVE,
            AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR,
            AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR,
            -> {
                require(checkedInAt != null && verificationMethod != null) {
                    "Present attendance must have check-in details."
                }
                require(excusedAbsenceReason == null && excusedByStaffId == null && excusedAt == null) {
                    "Present attendance must not have excused absence details."
                }
            }

            AttendancePresenceStatus.UNDECIDED,
            AttendancePresenceStatus.ABSENT,
            -> {
                require(checkedInAt == null && verificationMethod == null) {
                    "Only present attendance can have check-in details."
                }
                require(mutableIncidents.isEmpty()) {
                    "Only present attendance can have attendance incidents."
                }
                require(excusedAbsenceReason == null && excusedByStaffId == null && excusedAt == null) {
                    "Only excused absence can have approval details."
                }
            }

            AttendancePresenceStatus.EXCUSED_ABSENCE -> {
                val currentReason = excusedAbsenceReason
                require(checkedInAt == null && verificationMethod == null && mutableIncidents.isEmpty()) {
                    "Excused absence must not have check-in or incident details."
                }
                require(!currentReason.isNullOrBlank() && excusedByStaffId != null && excusedAt != null) {
                    "Excused absence must have reason and approval details."
                }
                require(currentReason.length <= MAX_EXCUSED_ABSENCE_REASON_LENGTH) {
                    "Excused absence reason must be $MAX_EXCUSED_ABSENCE_REASON_LENGTH characters or fewer."
                }
            }
        }
        require(mutableIncidents.size == incidents.size) { "The same attendance incident cannot be recorded twice." }
    }

    private companion object {
        const val MAX_EXCUSED_ABSENCE_REASON_LENGTH = 2_000
    }
}
