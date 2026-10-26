package backend.yappplus.auth.persistence

import backend.yappplus.user.OidcProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/** A transaction-scoped lock; the identity-derived key is never stored. */
@Component
internal class OidcIdentityLock(private val jdbc: JdbcTemplate) {
    fun acquire(provider: OidcProvider, subject: String) {
        jdbc.queryForList(
            "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
            "${provider.name}:$subject",
        )
    }
}
