package backend.yappplus.auth.persistence

import backend.yappplus.user.OidcProvider
import backend.yappplus.user.persistence.UserJpaEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

internal interface AuthUserJpaRepository : JpaRepository<UserJpaEntity, Long> {
    fun findByOidcProviderAndOidcSubject(provider: OidcProvider, subject: String): UserJpaEntity?
}

internal interface AuthMemberJpaRepository : JpaRepository<backend.yappplus.user.persistence.MemberJpaEntity, Long> {
    fun findByUser_Id(userId: Long): backend.yappplus.user.persistence.MemberJpaEntity?
}

internal interface RegistrationTokenJpaRepository : JpaRepository<RegistrationTokenJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select token from RegistrationTokenJpaEntity token where token.tokenHash = :tokenHash")
    fun findForUpdate(@Param("tokenHash") tokenHash: String): RegistrationTokenJpaEntity?
}

internal interface AuthSessionJpaRepository : JpaRepository<AuthSessionJpaEntity, java.util.UUID> {
    fun findByAccessTokenHash(accessTokenHash: String): AuthSessionJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select session from AuthSessionJpaEntity session where session.refreshTokenHash = :refreshTokenHash")
    fun findByRefreshTokenHashForUpdate(
        @Param("refreshTokenHash") refreshTokenHash: String,
    ): AuthSessionJpaEntity?
}

internal interface OidcAuthorizationAttemptJpaRepository : JpaRepository<OidcAuthorizationAttemptJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select attempt from OidcAuthorizationAttemptJpaEntity attempt where attempt.stateHash = :stateHash")
    fun findForUpdate(@Param("stateHash") stateHash: String): OidcAuthorizationAttemptJpaEntity?
}

internal interface OidcMobileHandoffJpaRepository : JpaRepository<OidcMobileHandoffJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select handoff from OidcMobileHandoffJpaEntity handoff where handoff.codeHash = :codeHash")
    fun findForUpdate(@Param("codeHash") codeHash: String): OidcMobileHandoffJpaEntity?
}

internal interface OidcCredentialConsumptionJpaRepository :
    JpaRepository<OidcCredentialConsumptionJpaEntity, String>
