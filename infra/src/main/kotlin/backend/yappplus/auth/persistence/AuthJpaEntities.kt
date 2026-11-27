package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.ClientType
import backend.yappplus.user.OidcProvider
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "registration_tokens")
internal class RegistrationTokenJpaEntity(
    @Id
    @Column(name = "token_hash", length = 64)
    var tokenHash: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Column(name = "oidc_subject", nullable = false, length = 255)
    var oidcSubject: String,

    @Column(name = "oidc_email", length = 320)
    var oidcEmail: String?,

    @Column(name = "apple_attempt_id")
    var appleAttemptId: UUID? = null,

    @Column(name = "verified_token_issued_at")
    var verifiedTokenIssuedAt: Instant? = null,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,
)

@Entity
@Table(name = "auth_sessions")
internal class AuthSessionJpaEntity(
    @Id
    @Column(name = "session_id")
    var sessionId: UUID,

    @Column(name = "user_id", nullable = false)
    var userId: Long,

    @Column(name = "access_token_hash", nullable = false, unique = true, length = 64)
    var accessTokenHash: String,

    @Column(name = "refresh_token_hash", nullable = false, unique = true, length = 64)
    var refreshTokenHash: String,

    @Column(name = "access_expires_at", nullable = false)
    var accessExpiresAt: Instant,

    @Column(name = "refresh_expires_at", nullable = false)
    var refreshExpiresAt: Instant,

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null,
)

@Entity
@Table(name = "oidc_authorization_attempts")
internal class OidcAuthorizationAttemptJpaEntity(
    @Id
    @Column(name = "state_hash", length = 64)
    var stateHash: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Enumerated(EnumType.STRING)
    @Column(name = "client_type", nullable = false, length = 20)
    var clientType: ClientType,

    @Column(name = "expected_nonce", nullable = false, length = 255)
    var expectedNonce: String,

    @Column(name = "pkce_verifier", length = 255)
    var pkceVerifier: String?,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,
)

@Entity
@Table(name = "oidc_mobile_handoffs")
internal class OidcMobileHandoffJpaEntity(
    @Id
    @Column(name = "code_hash", length = 64)
    var codeHash: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Column(name = "oidc_subject", nullable = false, length = 255)
    var oidcSubject: String,

    @Column(name = "oidc_email", length = 320)
    var oidcEmail: String?,

    @Column(name = "apple_attempt_id")
    var appleAttemptId: UUID? = null,

    @Column(name = "verified_token_issued_at")
    var verifiedTokenIssuedAt: Instant? = null,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,
)

@Entity
@Table(name = "oidc_credential_consumptions")
internal class OidcCredentialConsumptionJpaEntity(
    @Id
    @Column(name = "credential_fingerprint", length = 64)
    var credentialFingerprint: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,
)
