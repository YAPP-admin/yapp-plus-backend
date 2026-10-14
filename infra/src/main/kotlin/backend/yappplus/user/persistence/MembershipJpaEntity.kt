package backend.yappplus.user.persistence

import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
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
    name = "memberships",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_memberships_user_cohort",
            columnNames = ["user_id", "cohort_id"],
        ),
    ],
)
internal class MembershipJpaEntity(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    var user: UserJpaEntity,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", updatable = false)
    var member: MemberJpaEntity? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "cohort_id", nullable = false, updatable = false)
    var cohort: CohortJpaEntity,

    @Enumerated(EnumType.STRING)
    @Column(name = "joined_as", nullable = false, length = 20)
    var joinedAs: MembershipEntryRole,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: MembershipStatus,

    @Column(name = "is_admin", nullable = false)
    var isAdmin: Boolean = false,

    @Column(name = "joined_at", nullable = false, updatable = false)
    var joinedAt: Instant,

    @Column(name = "status_changed_at", nullable = false)
    var statusChangedAt: Instant,

    @Column(name = "withdrawn_at")
    var withdrawnAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
