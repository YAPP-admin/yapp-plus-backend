package backend.yappplus.user.persistence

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
import java.time.Instant

@Entity
@Table(name = "membership_status_histories")
internal class MembershipStatusHistoryJpaEntity(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "membership_id", nullable = false, updatable = false)
    var membership: MembershipJpaEntity,

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", nullable = false, updatable = false, length = 20)
    var previousStatus: MembershipStatus,

    @Enumerated(EnumType.STRING)
    @Column(name = "changed_status", nullable = false, updatable = false, length = 20)
    var changedStatus: MembershipStatus,

    @Column(name = "reason", length = 500)
    var reason: String? = null,

    @Column(name = "changed_at", nullable = false, updatable = false)
    var changedAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
