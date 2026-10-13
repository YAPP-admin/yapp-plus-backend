package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceIncidentType
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceReportAssignmentStatus
import backend.yappplus.attendance.AttendanceReportType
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
import java.time.LocalDate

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
    @Column(name = "cohort_id", nullable = false, updatable = false)
    var cohortId: Long,

    @Column(name = "session_id", nullable = false, updatable = false)
    var sessionId: Long,

    @Column(name = "membership_id", nullable = false, updatable = false)
    var membershipId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "presence_status", nullable = false, length = 20)
    var presenceStatus: AttendancePresenceStatus = AttendancePresenceStatus.UNDECIDED,

    @Column(name = "checked_in_at")
    var checkedInAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_method", length = 20)
    var verificationMethod: AttendanceVerificationMethod? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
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

    @Column(name = "cohort_id", nullable = false, updatable = false)
    var cohortId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "presence_status", nullable = false, updatable = false, length = 20)
    var presenceStatus: AttendancePresenceStatus,

    @Column(name = "checked_in_at", updatable = false)
    var checkedInAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_method", updatable = false, length = 20)
    var verificationMethod: AttendanceVerificationMethod? = null,

    @Column(name = "change_reason", nullable = false, updatable = false, length = 500)
    var changeReason: String,

    @Column(name = "changed_by_membership_id", nullable = false, updatable = false)
    var changedByMembershipId: Long,

    @Column(name = "changed_at", nullable = false, updatable = false)
    var changedAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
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

@Entity
@Table(
    name = "attendance_reports",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_reports_member_week",
            columnNames = ["membership_id", "cohort_id", "reporting_week_start"],
        ),
    ],
)
internal class AttendanceReportJpaEntity(
    @Column(name = "cohort_id", nullable = false, updatable = false)
    var cohortId: Long,

    @Column(name = "membership_id", nullable = false, updatable = false)
    var membershipId: Long,

    @Column(name = "reporting_week_start", nullable = false, updatable = false)
    var reportingWeekStart: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(name = "assignment_status", nullable = false, length = 30)
    var assignmentStatus: AttendanceReportAssignmentStatus = AttendanceReportAssignmentStatus.PENDING_ASSIGNMENT,

    @Column(name = "target_session_id")
    var targetSessionId: Long? = null,

    @Column(name = "submitted_at", nullable = false, updatable = false)
    var submittedAt: Instant,

    @Column(name = "assigned_by_membership_id")
    var assignedByMembershipId: Long? = null,

    @Column(name = "assigned_at")
    var assignedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "attendance_report_items",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_report_items_report_type",
            columnNames = ["attendance_report_id", "report_type"],
        ),
    ],
)
internal class AttendanceReportItemJpaEntity(
    @Column(name = "attendance_report_id", nullable = false, updatable = false)
    var attendanceReportId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "report_type", nullable = false, length = 20)
    var reportType: AttendanceReportType,

    @Column(name = "reason", nullable = false, columnDefinition = "TEXT")
    var reason: String,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "attendance_report_histories")
internal class AttendanceReportHistoryJpaEntity(
    @Column(name = "attendance_report_id", nullable = false, updatable = false)
    var attendanceReportId: Long,

    @Column(name = "cohort_id", nullable = false, updatable = false)
    var cohortId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "assignment_status", nullable = false, updatable = false, length = 30)
    var assignmentStatus: AttendanceReportAssignmentStatus,

    @Column(name = "target_session_id", updatable = false)
    var targetSessionId: Long? = null,

    @Column(name = "assigned_by_membership_id", updatable = false)
    var assignedByMembershipId: Long? = null,

    @Column(name = "assigned_at", updatable = false)
    var assignedAt: Instant? = null,

    @Column(name = "change_reason", nullable = false, updatable = false, length = 500)
    var changeReason: String,

    @Column(name = "changed_by_membership_id", nullable = false, updatable = false)
    var changedByMembershipId: Long,

    @Column(name = "changed_at", nullable = false, updatable = false)
    var changedAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "attendance_report_history_items",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_attendance_report_history_items_type",
            columnNames = ["attendance_report_history_id", "report_type"],
        ),
    ],
)
internal class AttendanceReportHistoryItemJpaEntity(
    @Column(name = "attendance_report_history_id", nullable = false, updatable = false)
    var attendanceReportHistoryId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "report_type", nullable = false, updatable = false, length = 20)
    var reportType: AttendanceReportType,

    @Column(name = "reason", nullable = false, updatable = false, columnDefinition = "TEXT")
    var reason: String,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
