package backend.yappplus.user.persistence

import backend.yappplus.user.AuthorityPrincipalType
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationAuthorityScope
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
    name = "generation_staff",
    uniqueConstraints = [UniqueConstraint(name = "uk_generation_staff_user_generation", columnNames = ["user_id", "generation_id"])],
)
internal class GenerationStaffJpaEntity(
    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "granted_at", nullable = false, updatable = false)
    var grantedAt: Instant,

    @Column(name = "granted_by_user_id", nullable = false, updatable = false)
    var grantedByUserId: Long,

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null,

    @Column(name = "revoked_by_user_id")
    var revokedByUserId: Long? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = grantedAt,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "user_global_authorities")
internal class UserGlobalAuthorityJpaEntity(
    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "authority", nullable = false, length = 40, updatable = false)
    var authority: GenerationAuthorityCode,

    @Column(name = "granted_at", nullable = false, updatable = false)
    var grantedAt: Instant,

    @Column(name = "granted_by_user_id", nullable = false, updatable = false)
    var grantedByUserId: Long,

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null,

    @Column(name = "revoked_by_user_id")
    var revokedByUserId: Long? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "generation_authority_policies",
    uniqueConstraints = [UniqueConstraint(name = "uk_generation_authority_policy", columnNames = ["principal_type", "generation_scope", "authority"])],
)
internal class GenerationAuthorityPolicyJpaEntity(
    @Enumerated(EnumType.STRING)
    @Column(name = "principal_type", nullable = false, length = 30)
    var principalType: AuthorityPrincipalType,

    @Enumerated(EnumType.STRING)
    @Column(name = "generation_scope", nullable = false, length = 20)
    var generationScope: GenerationAuthorityScope,

    @Enumerated(EnumType.STRING)
    @Column(name = "authority", nullable = false, length = 40)
    var authority: GenerationAuthorityCode,

    @Column(name = "enabled", nullable = false)
    var enabled: Boolean,

    @Column(name = "updated_by_user_id")
    var updatedByUserId: Long? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
