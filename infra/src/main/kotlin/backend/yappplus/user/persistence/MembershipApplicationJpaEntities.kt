package backend.yappplus.user.persistence

import backend.yappplus.user.GenerationRosterEntryStatus
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.MembershipApplicationStatus
import backend.yappplus.user.Position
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
    name = "generation_roster_entries",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_generation_roster_entries_generation_phone",
            columnNames = ["generation_id", "phone_number"],
        ),
    ],
)
internal class GenerationRosterEntryJpaEntity(
    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "name", nullable = false, length = 100)
    var name: String,

    @Column(name = "phone_number", nullable = false, length = 20)
    var phoneNumber: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "position", length = 20)
    var position: Position? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "roster_role", length = 20)
    var rosterRole: GenerationRosterRole? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: GenerationRosterEntryStatus = GenerationRosterEntryStatus.AVAILABLE,

    @Column(name = "registered_by_staff_id", nullable = false, updatable = false)
    var registeredByStaffId: Long,

    @Column(name = "matched_at")
    var matchedAt: Instant? = null,

    @Column(name = "cancelled_at")
    var cancelledAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "membership_applications")
internal class MembershipApplicationJpaEntity(
    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "roster_entry_id", updatable = false)
    var rosterEntryId: Long? = null,

    @Column(name = "applied_name", nullable = false, updatable = false, length = 100)
    var appliedName: String,

    @Column(name = "applied_phone_number", nullable = false, updatable = false, length = 20)
    var appliedPhoneNumber: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: MembershipApplicationStatus = MembershipApplicationStatus.PENDING,

    @Column(name = "submitted_at", nullable = false, updatable = false)
    var submittedAt: Instant,

    @Column(name = "reviewed_by_staff_id")
    var reviewedByStaffId: Long? = null,

    @Column(name = "reviewed_at")
    var reviewedAt: Instant? = null,

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    var rejectionReason: String? = null,

    @Column(name = "approved_membership_id")
    var approvedMembershipId: Long? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
