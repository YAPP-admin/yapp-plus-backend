package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import backend.yappplus.user.OidcProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal data class LeasedAppleRevoke(
    val id: UUID,
    val primaryAppId: String,
    val clientId: String,
    val subject: String,
    val encryptedToken: ByteArray,
    val attempts: Int,
    val createdAt: Instant,
    val owner: String,
)

/** Calls to this repository are short transactions; provider HTTP is never called under a DB lock. */
internal class AppleRevokeOutboxPersistence(
    private val jdbc: JdbcTemplate,
    private val identityLock: OidcIdentityLock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(transactionManager)

    fun lease(now: Instant, owner: String, limit: Int): List<LeasedAppleRevoke> =
        requireNotNull(transactions.execute {
            require(owner.isNotBlank() && limit in 1..100)
            val candidates = jdbc.query(
                """SELECT id, oidc_subject FROM apple_revoke_outbox
                   WHERE ((state IN ('READY', 'RETRY') AND next_attempt_at <= ?)
                       OR (state = 'LEASED' AND lease_until <= ?))
                     AND encrypted_refresh_token IS NOT NULL
                   ORDER BY next_attempt_at, created_at LIMIT ?""".trimIndent(),
                { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getString(2) },
                Timestamp.from(now), Timestamp.from(now), limit * 3,
            )
            val rows = mutableListOf<LeasedAppleRevoke>()
            candidates.forEach { (id, subject) ->
                if (rows.size >= limit) return@forEach
                identityLock.acquire(OidcProvider.APPLE, subject)
                val row = jdbc.query(
                """SELECT id, primary_app_id, client_id, oidc_subject, encrypted_refresh_token, attempts, created_at
                   FROM apple_revoke_outbox
                   WHERE id = ? AND ((state IN ('READY', 'RETRY') AND next_attempt_at <= ?)
                       OR (state = 'LEASED' AND lease_until <= ?))
                     AND encrypted_refresh_token IS NOT NULL
                   FOR UPDATE SKIP LOCKED""".trimIndent(),
                { rs, _ -> LeasedAppleRevoke(
                    rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getBytes(5), rs.getInt(6), rs.getTimestamp(7).toInstant(), owner,
                ) },
                id, Timestamp.from(now), Timestamp.from(now),
                ).singleOrNull() ?: return@forEach
                jdbc.update(
                    """UPDATE apple_revoke_outbox SET state = 'LEASED', lease_owner = ?, lease_until = ?
                       WHERE id = ?""".trimIndent(),
                    owner, Timestamp.from(now.plusSeconds(LEASE_SECONDS)), row.id,
                )
                rows += row
            }
            rows
        })

    fun succeed(item: LeasedAppleRevoke, now: Instant) = complete(item, now, "SUCCEEDED", null)

    fun terminal(item: LeasedAppleRevoke, now: Instant, reason: String) =
        complete(item, now, "TERMINAL", reason)

    fun retry(item: LeasedAppleRevoke, now: Instant, reason: String) {
        val nextAttempt = item.attempts + 1
        if (nextAttempt >= MAX_ATTEMPTS || Duration.between(item.createdAt, now) >= MAX_RETRY_AGE) {
            terminal(item, now, reason)
            return
        }
        val delaySeconds = (30L shl item.attempts.coerceAtMost(7)).coerceAtMost(3_600L)
        transactions.executeWithoutResult {
            identityLock.acquire(OidcProvider.APPLE, item.subject)
            jdbc.update(
                """UPDATE apple_revoke_outbox SET state = 'RETRY', attempts = attempts + 1,
                   next_attempt_at = ?, lease_owner = NULL, lease_until = NULL, last_error_code = ?
                   WHERE id = ? AND state = 'LEASED' AND lease_owner = ?""".trimIndent(),
                Timestamp.from(now.plusSeconds(delaySeconds)), safeReason(reason), item.id, item.owner,
            )
        }
    }

    fun purgeTerminalTokens(now: Instant): Int = requireNotNull(transactions.execute {
        jdbc.update(
            """UPDATE apple_revoke_outbox SET encrypted_refresh_token = NULL
               WHERE state = 'TERMINAL' AND encrypted_refresh_token IS NOT NULL
                 AND completed_at <= ?""".trimIndent(),
            Timestamp.from(now.minus(TERMINAL_RETENTION)),
        )
    })

    fun unresolvedCount(): Int = jdbc.queryForObject(
        "SELECT COUNT(*) FROM apple_revoke_outbox WHERE state <> 'SUCCEEDED'",
        Int::class.java,
    ) ?: 0

    /** Restricted operator recovery: close a newer generation before any old token can be sent again. */
    fun requeueTerminal(id: UUID, now: Instant): Boolean = requireNotNull(transactions.execute {
        val subject = jdbc.query(
            "SELECT oidc_subject FROM apple_revoke_outbox WHERE id = ?",
            { rs, _ -> rs.getString(1) }, id,
        ).singleOrNull() ?: return@execute false
        identityLock.acquire(OidcProvider.APPLE, subject)
        val row = jdbc.query(
            "SELECT state, encrypted_refresh_token FROM apple_revoke_outbox WHERE id = ? FOR UPDATE",
            { rs, _ -> rs.getString(1) to rs.getBytes(2) }, id,
        ).singleOrNull() ?: return@execute false
        if (row.first != "TERMINAL" || row.second == null) return@execute false
        jdbc.update(
            """UPDATE auth_sessions SET revoked_at = ? WHERE user_id IN
               (SELECT user_id FROM apple_identity_states WHERE oidc_subject = ? AND user_id IS NOT NULL)
               AND revoked_at IS NULL""".trimIndent(), Timestamp.from(now), subject,
        )
        jdbc.update(
            """UPDATE apple_identity_states SET status = CASE WHEN status = 'PERMANENTLY_BLOCKED' THEN status ELSE 'REVOKED' END,
               last_event_at = GREATEST(COALESCE(last_event_at, ?), ?), updated_at = ? WHERE oidc_subject = ?""".trimIndent(),
            Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), subject,
        )
        jdbc.update(
            """UPDATE apple_revoke_outbox SET state = 'READY', attempts = 0, next_attempt_at = ?,
               lease_owner = NULL, lease_until = NULL, completed_at = NULL WHERE id = ?""".trimIndent(),
            Timestamp.from(now), id,
        ) == 1
    })

    private fun complete(item: LeasedAppleRevoke, now: Instant, state: String, reason: String?) {
        transactions.executeWithoutResult {
            identityLock.acquire(OidcProvider.APPLE, item.subject)
            val changed = jdbc.update(
                """UPDATE apple_revoke_outbox SET state = ?, attempts = attempts + 1,
                   encrypted_refresh_token = CASE WHEN ? = 'SUCCEEDED' THEN NULL ELSE encrypted_refresh_token END,
                   lease_owner = NULL, lease_until = NULL, last_error_code = ?, completed_at = ?
                   WHERE id = ? AND state = 'LEASED' AND lease_owner = ?""".trimIndent(),
                state, state, reason?.let(::safeReason), Timestamp.from(now), item.id, item.owner,
            )
            if (changed == 1) {
                jdbc.update(
                    """INSERT INTO apple_identity_states(primary_app_id, oidc_subject, unbound_at, last_revoke_completed_at, reactivation_not_before)
                       VALUES (?, ?, ?, ?, ?) ON CONFLICT (primary_app_id, oidc_subject) DO UPDATE
                       SET unbound_at = CASE WHEN apple_identity_states.user_id IS NULL THEN COALESCE(apple_identity_states.unbound_at, EXCLUDED.unbound_at) ELSE apple_identity_states.unbound_at END,
                           last_revoke_completed_at = GREATEST(COALESCE(apple_identity_states.last_revoke_completed_at, EXCLUDED.last_revoke_completed_at), EXCLUDED.last_revoke_completed_at),
                           reactivation_not_before = GREATEST(COALESCE(apple_identity_states.reactivation_not_before, EXCLUDED.reactivation_not_before), EXCLUDED.reactivation_not_before),
                           updated_at = ?""".trimIndent(),
                    item.primaryAppId, item.subject, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now.plusSeconds(REACTIVATION_GRACE_SECONDS)), Timestamp.from(now),
                )
            }
        }
    }

    private fun safeReason(value: String): String = value.take(64).filter { it.isLetterOrDigit() || it == '_' }

    internal companion object {
        const val LEASE_SECONDS = 120L
        const val REACTIVATION_GRACE_SECONDS = 300L
        const val MAX_ATTEMPTS = 8
        val MAX_RETRY_AGE: Duration = Duration.ofHours(24)
        val TERMINAL_RETENTION: Duration = Duration.ofDays(7)
    }
}

/** Separate gate from Apple login and notification reception. */
internal class AppleRevokeWorker(
    private val outbox: AppleRevokeOutboxPersistence,
    private val cipher: AppleCredentialCipher,
    private val client: AppleTokenRevoker,
    private val clock: Clock = Clock.systemUTC(),
    private val enabled: Boolean = false,
) {
    fun runOnce(limit: Int = 25): Int {
        if (!enabled) return 0
        val now = clock.instant()
        val owner = UUID.randomUUID().toString()
        val rows = outbox.lease(now, owner, limit)
        rows.forEach { row ->
            val result = try {
                val token = cipher.decrypt(row.encryptedToken, row.clientId, row.subject)
                client.revoke(row.clientId, token)
            } catch (_: Exception) {
                AppleRevokeResult.Retry("credential_unavailable")
            }
            when (result) {
                AppleRevokeResult.Succeeded -> outbox.succeed(row, clock.instant())
                is AppleRevokeResult.Retry -> outbox.retry(row, clock.instant(), result.reason)
                is AppleRevokeResult.Terminal -> outbox.terminal(row, clock.instant(), result.reason)
            }
        }
        return rows.size
    }
}
