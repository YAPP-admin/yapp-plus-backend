package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionInvalidException
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

@Repository
internal class JpaAuthenticationDecisionAdapter(
    private val identityLock: OidcIdentityLock,
    private val users: AuthUserJpaRepository,
    private val registrationTokens: RegistrationTokenPort,
    private val sessions: SessionPort,
    transactionManager: PlatformTransactionManager,
) : AuthenticationDecisionPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun authenticate(identity: OidcIdentity, now: Instant, registrationTokenTtlSeconds: Long): AuthenticationResult =
        requireNotNull(transactions.execute {
            identityLock.acquire(identity.provider, identity.subject)
            val existingId = users.findActiveIdByIdentity(identity.provider, identity.subject)
            if (existingId == null) {
                AuthenticationResult.SignupRequired(
                    registrationTokens.issue(identity, now.plusSeconds(registrationTokenTtlSeconds)),
                )
            } else {
                val locked = users.findForUpdate(existingId)
                    ?.takeIf { it.deletedAt == null && it.oidcProvider == identity.provider && it.oidcSubject == identity.subject }
                    ?: throw SessionInvalidException()
                AuthenticationResult.SignedIn(locked.toRecord(), sessions.issue(requireNotNull(locked.id), now))
            }
        })
}
