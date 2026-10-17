package backend.yappplus.user.persistence

import backend.yappplus.user.AuthorityPrincipalType
import backend.yappplus.user.GenerationAuthorityCode
import backend.yappplus.user.GenerationAuthorityScope
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import jakarta.persistence.LockModeType

internal interface GenerationStaffJpaRepository : JpaRepository<GenerationStaffJpaEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        "select staff from GenerationStaffJpaEntity staff " +
            "where staff.userId = :userId and staff.generationId = :generationId " +
            "and staff.revokedAt is null",
    )
    fun findActiveForUpdate(
        @Param("userId") userId: Long,
        @Param("generationId") generationId: Long,
    ): GenerationStaffJpaEntity?

    @Query(
        "select staff from GenerationStaffJpaEntity staff " +
            "where staff.userId = :userId and staff.generationId = :generationId " +
            "and staff.grantedAt <= :now and (staff.revokedAt is null or staff.revokedAt > :now)",
    )
    fun findActive(
        @Param("userId") userId: Long,
        @Param("generationId") generationId: Long,
        @Param("now") now: Instant,
    ): GenerationStaffJpaEntity?

    @Query(
        "select staff from GenerationStaffJpaEntity staff " +
            "where staff.userId = :userId and staff.grantedAt <= :now " +
            "and (staff.revokedAt is null or staff.revokedAt > :now)",
    )
    fun findAllActive(@Param("userId") userId: Long, @Param("now") now: Instant): List<GenerationStaffJpaEntity>
}

internal interface UserGlobalAuthorityJpaRepository : JpaRepository<UserGlobalAuthorityJpaEntity, Long> {
    @Query(
        "select authority from UserGlobalAuthorityJpaEntity authority " +
            "where authority.userId = :userId and authority.authority = :authority " +
            "and authority.grantedAt <= :now and (authority.revokedAt is null or authority.revokedAt > :now)",
    )
    fun findActive(
        @Param("userId") userId: Long,
        @Param("authority") authority: GenerationAuthorityCode,
        @Param("now") now: Instant,
    ): UserGlobalAuthorityJpaEntity?
}

internal interface GenerationAuthorityPolicyJpaRepository : JpaRepository<GenerationAuthorityPolicyJpaEntity, Long> {
    fun findByPrincipalTypeAndGenerationScopeAndAuthority(
        principalType: AuthorityPrincipalType,
        generationScope: GenerationAuthorityScope,
        authority: GenerationAuthorityCode,
    ): GenerationAuthorityPolicyJpaEntity?
}
