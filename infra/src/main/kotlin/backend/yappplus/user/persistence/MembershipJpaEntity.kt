package backend.yappplus.user.persistence

import backend.yappplus.user.MembershipEntryRole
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
    name = "memberships",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_memberships_user_generation",
            columnNames = ["user_id", "generation_id"],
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
    @JoinColumn(name = "generation_id", nullable = false, updatable = false)
    var generation: GenerationJpaEntity,

    @Enumerated(EnumType.STRING)
    @Column(name = "joined_as", nullable = false, length = 20)
    var joinedAs: MembershipEntryRole,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: MembershipStatus,

    @Enumerated(EnumType.STRING)
    @Column(name = "position", length = 20)
    var position: Position? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "team_id")
    var team: TeamJpaEntity? = null,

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
