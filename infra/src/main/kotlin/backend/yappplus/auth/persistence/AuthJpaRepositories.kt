package backend.yappplus.auth.persistence

import backend.yappplus.user.OidcProvider
import backend.yappplus.user.persistence.UserJpaEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

internal data class OidcIdentityLookup(val provider: OidcProvider, val subject: String)

internal interface AuthUserJpaRepository : JpaRepository<UserJpaEntity, Long> {
    fun findByOidcProviderAndOidcSubject(provider: OidcProvider, subject: String): UserJpaEntity?

    @Query("select user.id from UserJpaEntity user where user.oidcProvider = :provider and user.oidcSubject = :subject and user.deletedAt is null")
    fun findActiveIdByIdentity(@Param("provider") provider: OidcProvider, @Param("subject") subject: String): Long?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from UserJpaEntity user where user.id = :id")
    fun findForUpdate(@Param("id") id: Long): UserJpaEntity?
}

internal interface AuthMemberJpaRepository : JpaRepository<backend.yappplus.user.persistence.MemberJpaEntity, Long> {
    fun findByUser_Id(userId: Long): backend.yappplus.user.persistence.MemberJpaEntity?
}

internal interface RegistrationTokenJpaRepository : JpaRepository<RegistrationTokenJpaEntity, String> {
    @Query("select new backend.yappplus.auth.persistence.OidcIdentityLookup(token.oidcProvider, token.oidcSubject) from RegistrationTokenJpaEntity token where token.tokenHash = :tokenHash")
    fun findIdentity(@Param("tokenHash") tokenHash: String): OidcIdentityLookup?
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select token from RegistrationTokenJpaEntity token where token.tokenHash = :tokenHash")
    fun findForUpdate(@Param("tokenHash") tokenHash: String): RegistrationTokenJpaEntity?
}

internal interface AuthSessionJpaRepository : JpaRepository<AuthSessionJpaEntity, java.util.UUID> {
    fun findByAccessTokenHash(accessTokenHash: String): AuthSessionJpaEntity?
    @Query("select session.userId from AuthSessionJpaEntity session where session.refreshTokenHash = :refreshTokenHash")
    fun findUserIdByRefreshTokenHash(@Param("refreshTokenHash") refreshTokenHash: String): Long?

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
    @Query("select new backend.yappplus.auth.persistence.OidcIdentityLookup(handoff.oidcProvider, handoff.oidcSubject) from OidcMobileHandoffJpaEntity handoff where handoff.codeHash = :codeHash")
    fun findIdentity(@Param("codeHash") codeHash: String): OidcIdentityLookup?
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select handoff from OidcMobileHandoffJpaEntity handoff where handoff.codeHash = :codeHash")
    fun findForUpdate(@Param("codeHash") codeHash: String): OidcMobileHandoffJpaEntity?
}

internal interface OidcCredentialConsumptionJpaRepository :
    JpaRepository<OidcCredentialConsumptionJpaEntity, String>
