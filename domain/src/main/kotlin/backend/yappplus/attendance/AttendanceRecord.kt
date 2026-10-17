package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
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
    ABSENT,
}

enum class AttendanceVerificationMethod {
    CODE,
    ADMIN,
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
) {
    var presenceStatus: AttendancePresenceStatus = presenceStatus
        private set

    var checkedInAt: Instant? = checkedInAt
        private set

    var verificationMethod: AttendanceVerificationMethod? = verificationMethod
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
            AttendancePresenceStatus.PRESENT -> {
                require(checkedInAt != null && verificationMethod != null) {
                    "Present attendance must have check-in details."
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
            }
        }
        require(mutableIncidents.size == incidents.size) { "The same attendance incident cannot be recorded twice." }
    }
}
