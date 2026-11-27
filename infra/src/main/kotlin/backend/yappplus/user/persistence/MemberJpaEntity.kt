package backend.yappplus.user.persistence

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberReviewSource
import backend.yappplus.user.MemberRole
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant

@Entity
@Table(
    name = "members",
    uniqueConstraints = [UniqueConstraint(name = "uk_members_user", columnNames = ["user_id"])],
)
internal class MemberJpaEntity(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    var user: UserJpaEntity,

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", nullable = false, length = 20)
    var reviewStatus: MemberReviewStatus = MemberReviewStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(name = "review_source", length = 20)
    var reviewSource: MemberReviewSource? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 20)
    var role: MemberRole? = null,

    @Column(name = "reviewed_by_staff_id")
    var reviewedByStaffId: Long? = null,

    @Column(name = "reviewed_at")
    var reviewedAt: Instant? = null,

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    var rejectionReason: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "member_review_histories")
internal class MemberReviewHistoryJpaEntity(
    @Column(name = "member_id", nullable = false, updatable = false)
    var memberId: Long,

    @Column(name = "event_type", nullable = false, length = 40, updatable = false)
    var eventType: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "review_source", length = 20, updatable = false)
    var reviewSource: MemberReviewSource? = null,

    @Column(name = "reviewed_by_staff_id", updatable = false)
    var reviewedByStaffId: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 20, updatable = false)
    var role: MemberRole? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "roster_role_snapshot", length = 20, updatable = false)
    var rosterRoleSnapshot: GenerationRosterRole? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "selected_membership_status", length = 20, updatable = false)
    var selectedMembershipStatus: MembershipStatus? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "position", length = 20, updatable = false)
    var position: Position? = null,

    @Column(name = "generation_id", updatable = false)
    var generationId: Long? = null,

    @Column(name = "roster_entry_id", updatable = false)
    var rosterEntryId: Long? = null,

    @Column(name = "rejection_reason", columnDefinition = "TEXT", updatable = false)
    var rejectionReason: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
