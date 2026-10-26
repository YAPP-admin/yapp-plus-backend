package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.AuthenticationResult
import backend.yappplus.auth.application.HandoffAuthenticationPort
import backend.yappplus.auth.application.OidcPort
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

@Repository
internal class JpaHandoffAuthenticationAdapter(
    private val oidc: OidcPort,
    private val decision: AuthenticationDecisionPort,
    transactionManager: PlatformTransactionManager,
) : HandoffAuthenticationPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun authenticate(code: String, now: Instant, registrationTokenTtlSeconds: Long): AuthenticationResult =
        requireNotNull(transactions.execute {
            val identity = oidc.consumeMobileHandoff(code)
            decision.authenticate(identity, now, registrationTokenTtlSeconds)
        })
}
