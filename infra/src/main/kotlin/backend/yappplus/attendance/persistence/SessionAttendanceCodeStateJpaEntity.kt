package backend.yappplus.attendance.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "session_attendance_code_states")
internal class SessionAttendanceCodeStateJpaEntity(
    @Id
    @Column(name = "session_id", nullable = false, updatable = false)
    var sessionId: Long,

    @Column(name = "cohort_id", nullable = false, updatable = false)
    var cohortId: Long,

    @Column(name = "current_code", nullable = false, columnDefinition = "SMALLINT")
    var currentCode: Short,

    @Column(name = "revision", nullable = false)
    var revision: Long = 1,

    @Column(name = "first_issued_at", nullable = false, updatable = false)
    var firstIssuedAt: Instant,

    @Column(name = "last_issued_at", nullable = false)
    var lastIssuedAt: Instant,

    @Column(name = "last_issued_by_membership_id", nullable = false)
    var lastIssuedByMembershipId: Long,
)
