package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.OidcAuthorizationException
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.user.OidcProvider
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

internal data class OidcAuthorizationAttempt(
    val provider: OidcProvider,
    val clientType: ClientType,
    val expectedNonce: String,
    val pkceVerifier: String?,
)

internal interface OidcStateStore {
    fun createAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        clientType: ClientType,
        expectedNonce: String,
        pkceVerifier: String?,
        expiresAt: Instant,
    )

    fun consumeAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        now: Instant,
    ): OidcAuthorizationAttempt

    fun createMobileHandoff(codeHash: String, identity: OidcIdentity, expiresAt: Instant)
    fun consumeMobileHandoff(codeHash: String, now: Instant): OidcIdentity
    fun recordCredentialConsumption(fingerprint: String, provider: OidcProvider, expiresAt: Instant)
}

@Repository
internal class JpaOidcStateStore(
    private val authorizationAttemptRepository: OidcAuthorizationAttemptJpaRepository,
    private val mobileHandoffRepository: OidcMobileHandoffJpaRepository,
    private val credentialConsumptionRepository: OidcCredentialConsumptionJpaRepository,
    private val identityLock: OidcIdentityLock,
) : OidcStateStore {
    @Transactional
    override fun createAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        clientType: ClientType,
        expectedNonce: String,
        pkceVerifier: String?,
        expiresAt: Instant,
    ) {
        authorizationAttemptRepository.save(
            OidcAuthorizationAttemptJpaEntity(
                stateHash = stateHash,
                oidcProvider = provider,
                clientType = clientType,
                expectedNonce = expectedNonce,
                pkceVerifier = pkceVerifier,
                expiresAt = expiresAt,
            ),
        )
    }

    @Transactional
    override fun consumeAuthorizationAttempt(
        stateHash: String,
        provider: OidcProvider,
        now: Instant,
    ): OidcAuthorizationAttempt {
        val entity = authorizationAttemptRepository.findForUpdate(stateHash)
            ?: throw OidcAuthorizationException("Unknown OIDC state.")
        if (entity.oidcProvider != provider) throw OidcAuthorizationException("OIDC provider does not match state.")
        if (entity.consumedAt != null || !entity.expiresAt.isAfter(now)) {
            throw OidcAuthorizationException("OIDC state is expired or already used.")
        }
        entity.consumedAt = now
        return OidcAuthorizationAttempt(
            provider = entity.oidcProvider,
            clientType = entity.clientType,
            expectedNonce = entity.expectedNonce,
            pkceVerifier = entity.pkceVerifier,
        )
    }

    @Transactional
    override fun createMobileHandoff(codeHash: String, identity: OidcIdentity, expiresAt: Instant) {
        identityLock.acquire(identity.provider, identity.subject)
        mobileHandoffRepository.save(
            OidcMobileHandoffJpaEntity(
                codeHash = codeHash,
                oidcProvider = identity.provider,
                oidcSubject = identity.subject,
                oidcEmail = identity.email,
                appleAttemptId = identity.appleAttemptId,
                verifiedTokenIssuedAt = identity.verifiedTokenIssuedAt,
                expiresAt = expiresAt,
            ),
        )
    }

    @Transactional
    override fun consumeMobileHandoff(codeHash: String, now: Instant): OidcIdentity {
        val candidate = mobileHandoffRepository.findIdentity(codeHash)
            ?: throw OidcAuthorizationException("Unknown mobile handoff.")
        identityLock.acquire(candidate.provider, candidate.subject)
        val entity = mobileHandoffRepository.findForUpdate(codeHash)
            ?: throw OidcAuthorizationException("Unknown mobile handoff.")
        if (entity.consumedAt != null || !entity.expiresAt.isAfter(now)) {
            throw OidcAuthorizationException("Mobile handoff is expired or already used.")
        }
        entity.consumedAt = now
        return OidcIdentity(entity.oidcProvider, entity.oidcSubject, entity.oidcEmail, entity.appleAttemptId, entity.verifiedTokenIssuedAt)
    }

    @Transactional
    override fun recordCredentialConsumption(fingerprint: String, provider: OidcProvider, expiresAt: Instant) {
        if (credentialConsumptionRepository.existsById(fingerprint)) {
            throw OidcAuthenticationException("OIDC credential has already been used.")
        }
        try {
            credentialConsumptionRepository.saveAndFlush(
                OidcCredentialConsumptionJpaEntity(
                    credentialFingerprint = fingerprint,
                    oidcProvider = provider,
                    expiresAt = expiresAt,
                ),
            )
        } catch (exception: DataIntegrityViolationException) {
            throw OidcAuthenticationException("OIDC credential has already been used.", exception)
        }
    }
}
