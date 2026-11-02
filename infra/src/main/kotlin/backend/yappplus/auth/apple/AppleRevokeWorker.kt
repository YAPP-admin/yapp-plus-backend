package backend.yappplus.auth.apple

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
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(transactionManager)

    fun lease(now: Instant, owner: String, limit: Int): List<LeasedAppleRevoke> =
        requireNotNull(transactions.execute {
            require(owner.isNotBlank() && limit in 1..100)
            val rows = jdbc.query(
                """SELECT id, client_id, oidc_subject, encrypted_refresh_token, attempts, created_at
                   FROM apple_revoke_outbox
                   WHERE ((state IN ('READY', 'RETRY') AND next_attempt_at <= ?)
                       OR (state = 'LEASED' AND lease_until <= ?))
                     AND encrypted_refresh_token IS NOT NULL
                   ORDER BY next_attempt_at, created_at LIMIT ? FOR UPDATE SKIP LOCKED""".trimIndent(),
                { rs, _ -> LeasedAppleRevoke(
                    rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3),
                    rs.getBytes(4), rs.getInt(5), rs.getTimestamp(6).toInstant(), owner,
                ) },
                Timestamp.from(now), Timestamp.from(now), limit,
            )
            rows.forEach { row ->
                jdbc.update(
                    """UPDATE apple_revoke_outbox SET state = 'LEASED', lease_owner = ?, lease_until = ?
                       WHERE id = ?""".trimIndent(),
                    owner, Timestamp.from(now.plusSeconds(LEASE_SECONDS)), row.id,
                )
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

    private fun complete(item: LeasedAppleRevoke, now: Instant, state: String, reason: String?) {
        transactions.executeWithoutResult {
            jdbc.update(
                """UPDATE apple_revoke_outbox SET state = ?, attempts = attempts + 1,
                   encrypted_refresh_token = CASE WHEN ? = 'SUCCEEDED' THEN NULL ELSE encrypted_refresh_token END,
                   lease_owner = NULL, lease_until = NULL, last_error_code = ?, completed_at = ?
                   WHERE id = ? AND state = 'LEASED' AND lease_owner = ?""".trimIndent(),
                state, state, reason?.let(::safeReason), Timestamp.from(now), item.id, item.owner,
            )
        }
    }

    private fun safeReason(value: String): String = value.take(64).filter { it.isLetterOrDigit() || it == '_' }

    internal companion object {
        const val LEASE_SECONDS = 120L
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
        outbox.purgeTerminalTokens(clock.instant())
        return rows.size
    }
}
