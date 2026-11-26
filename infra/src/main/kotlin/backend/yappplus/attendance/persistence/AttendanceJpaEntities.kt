package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceIncidentType
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceVerificationMethod
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant

@Entity
@Table(
    name = "attendance_records",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_records_session_membership",
            columnNames = ["session_id", "membership_id"],
        ),
    ],
)
internal class AttendanceRecordJpaEntity(
    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "session_id", nullable = false, updatable = false)
    var sessionId: Long,

    @Column(name = "membership_id", nullable = false, updatable = false)
    var membershipId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "presence_status", nullable = false, length = 30)
    var presenceStatus: AttendancePresenceStatus = AttendancePresenceStatus.UNDECIDED,

    @Column(name = "checked_in_at")
    var checkedInAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_method", length = 20)
    var verificationMethod: AttendanceVerificationMethod? = null,

    @Column(name = "excused_absence_reason", columnDefinition = "TEXT")
    var excusedAbsenceReason: String? = null,

    @Column(name = "excused_by_staff_id")
    var excusedByStaffId: Long? = null,

    @Column(name = "excused_at")
    var excusedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "staff_override_policy_version", nullable = false)
    var staffOverridePolicyVersion: Short = 1,
)

@Entity
@Table(
    name = "attendance_incidents",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_incidents_record_type",
            columnNames = ["attendance_record_id", "incident_type"],
        ),
    ],
)
internal class AttendanceIncidentJpaEntity(
    @Column(name = "attendance_record_id", nullable = false, updatable = false)
    var attendanceRecordId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "incident_type", nullable = false, length = 20)
    var incidentType: AttendanceIncidentType,

    @Column(name = "occurred_at", nullable = false)
    var occurredAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "attendance_record_histories")
internal class AttendanceRecordHistoryJpaEntity(
    @Column(name = "attendance_record_id", nullable = false, updatable = false)
    var attendanceRecordId: Long,

    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "presence_status", nullable = false, updatable = false, length = 30)
    var presenceStatus: AttendancePresenceStatus,

    @Column(name = "checked_in_at", updatable = false)
    var checkedInAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_method", updatable = false, length = 20)
    var verificationMethod: AttendanceVerificationMethod? = null,

    @Column(name = "excused_absence_reason", updatable = false, columnDefinition = "TEXT")
    var excusedAbsenceReason: String? = null,

    @Column(name = "excused_by_staff_id", updatable = false)
    var excusedByStaffId: Long? = null,

    @Column(name = "excused_at", updatable = false)
    var excusedAt: Instant? = null,

    @Column(name = "change_reason", nullable = false, updatable = false, length = 500)
    var changeReason: String,

    @Column(name = "changed_by_staff_id", nullable = false, updatable = false)
    var changedByStaffId: Long,

    @Column(name = "changed_at", nullable = false, updatable = false)
    var changedAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "staff_override_policy_version", nullable = false, updatable = false)
    var staffOverridePolicyVersion: Short = 1,

    @Enumerated(EnumType.STRING)
    @Column(name = "staff_override_status", length = 30, updatable = false)
    var staffOverrideStatus: AttendancePresenceStatus? = null,
)

@Entity
@Table(
    name = "attendance_record_history_incidents",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_record_history_incidents_type",
            columnNames = ["attendance_record_history_id", "incident_type"],
        ),
    ],
)
internal class AttendanceRecordHistoryIncidentJpaEntity(
    @Column(name = "attendance_record_history_id", nullable = false, updatable = false)
    var attendanceRecordHistoryId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "incident_type", nullable = false, updatable = false, length = 20)
    var incidentType: AttendanceIncidentType,

    @Column(name = "occurred_at", nullable = false, updatable = false)
    var occurredAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
