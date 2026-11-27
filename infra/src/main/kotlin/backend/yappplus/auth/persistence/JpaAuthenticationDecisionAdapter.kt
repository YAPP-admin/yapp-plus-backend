package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.AppleLifecycleUnavailableException
import backend.yappplus.auth.application.AppleRevokePendingException
import backend.yappplus.auth.apple.AppleAccountEventPersistence
import backend.yappplus.auth.apple.AppleCredentialPersistence
import backend.yappplus.auth.apple.AppleIdentityBlockedException
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.user.OidcProvider
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

@Repository
internal class JpaAuthenticationDecisionAdapter(
    private val jdbc: org.springframework.jdbc.core.JdbcTemplate,
    private val identityLock: OidcIdentityLock,
    private val users: AuthUserJpaRepository,
    private val registrationTokens: RegistrationTokenPort,
    private val sessions: SessionPort,
    private val approval: backend.yappplus.user.application.MemberApprovalQueryPort,
    transactionManager: PlatformTransactionManager,
    private val appleEvents: AppleAccountEventPersistence? = null,
    private val appleCredentials: AppleCredentialPersistence? = null,
    private val oidcProperties: OidcProperties? = null,
) : AuthenticationDecisionPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun authenticate(identity: OidcIdentity, now: Instant, registrationTokenTtlSeconds: Long): AuthenticationResult =
        requireNotNull(transactions.execute {
            backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
            if (identity.provider == OidcProvider.APPLE && identity.verifiedTokenIssuedAt == null) {
                throw OidcAuthenticationException("A fresh Apple authentication is required.")
            }
            identityLock.acquire(identity.provider, identity.subject)
            identity.verifiedTokenIssuedAt?.takeIf { identity.provider == OidcProvider.APPLE }?.let { issuedAt ->
                try {
                    (appleEvents ?: throw AppleLifecycleUnavailableException())
                        .assertRevokeClear(oidcProperties?.apple?.iosClientId.orEmpty(), identity.subject, issuedAt, now)
                } catch (exception: AppleRevokePendingException) {
                    throw exception
                } catch (_: Exception) { throw AppleLifecycleUnavailableException() }
            }
            val existingId = users.findActiveIdByIdentity(identity.provider, identity.subject)
            if (existingId == null) {
                AuthenticationResult.SignupRequired(
                    registrationTokens.issue(identity, now.plusSeconds(registrationTokenTtlSeconds)),
                )
            } else {
                val locked = users.findForUpdate(existingId)
                    ?.takeIf { it.deletedAt == null && it.oidcProvider == identity.provider && it.oidcSubject == identity.subject }
                    ?: throw SessionInvalidException()
                identity.verifiedTokenIssuedAt?.takeIf { identity.provider == OidcProvider.APPLE }?.let { issuedAt ->
                    try {
                        (appleEvents ?: throw OidcAuthenticationException("Apple identity checks are unavailable."))
                            .recordAuthentication(oidcProperties?.apple?.iosClientId.orEmpty(), identity.subject, requireNotNull(locked.id), issuedAt)
                    } catch (_: AppleIdentityBlockedException) {
                        throw OidcAuthenticationException("Apple identity is unavailable.")
                    } catch (exception: AppleRevokePendingException) {
                        throw exception
                    } catch (_: Exception) {
                        throw AppleLifecycleUnavailableException()
                    }
                    identity.appleAttemptId?.let { attempt ->
                        try {
                            (appleCredentials ?: throw AppleLifecycleUnavailableException())
                                .attach(attempt, identity.subject, requireNotNull(locked.id), now)
                        } catch (_: Exception) { throw AppleLifecycleUnavailableException() }
                    }
                }
                val reviewStatus = approval.findReviewStatus(backend.yappplus.user.UserId(requireNotNull(locked.id)))
                AuthenticationResult.SignedIn(locked.toRecord(), sessions.issue(requireNotNull(locked.id), now), reviewStatus)
            }
        })
}
