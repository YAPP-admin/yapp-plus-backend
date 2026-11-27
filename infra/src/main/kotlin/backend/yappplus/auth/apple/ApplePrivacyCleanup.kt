package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import backend.yappplus.user.OidcProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

/** Removes withdrawn-subject links after operational revoke and replay windows expire. */
internal class ApplePrivacyCleanup(
    private val jdbc: JdbcTemplate,
    private val identityLock: OidcIdentityLock,
    manager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(manager)

    fun runOnce(now: Instant, limit: Int = 50): Int {
        require(limit in 1..100)
        val cutoff = Timestamp.from(now.minus(SUBJECT_RETENTION))
        val subjects = jdbc.query(
            """SELECT oidc_subject FROM (
                 SELECT oidc_subject FROM apple_identity_states WHERE unbound_at <= ?
                 UNION SELECT oidc_subject FROM apple_revoke_outbox
                   WHERE oidc_subject IS NOT NULL AND state IN ('SUCCEEDED', 'TERMINAL') AND completed_at <= ?
                 UNION SELECT oidc_subject FROM apple_notification_receipts
                   WHERE oidc_subject IS NOT NULL AND processed_at <= ?
               ) old_subjects WHERE oidc_subject IS NOT NULL LIMIT ?""".trimIndent(),
            { rs, _ -> rs.getString(1) }, cutoff, cutoff, cutoff, limit,
        )
        var processed = 0
        subjects.forEach { subject ->
            transactions.executeWithoutResult {
                identityLock.acquire(OidcProvider.APPLE, subject)
                jdbc.update(
                    """UPDATE apple_revoke_outbox SET encrypted_refresh_token = NULL, oidc_subject = NULL
                       WHERE oidc_subject = ? AND state IN ('SUCCEEDED', 'TERMINAL') AND completed_at <= ?""".trimIndent(),
                    subject, cutoff,
                )
                jdbc.update(
                    "UPDATE apple_notification_receipts SET oidc_subject = NULL WHERE oidc_subject = ? AND processed_at <= ?",
                    subject, cutoff,
                )
                val states = jdbc.query(
                    """SELECT primary_app_id, status, user_id, generation_started_at, unbound_at, last_revoke_completed_at
                       FROM apple_identity_states WHERE oidc_subject = ? FOR UPDATE""".trimIndent(),
                    { rs, _ -> State(
                        rs.getString(1), rs.getString(2), rs.getLong(3).takeUnless { rs.wasNull() },
                        rs.getTimestamp(4)?.toInstant(), rs.getTimestamp(5)?.toInstant(), rs.getTimestamp(6)?.toInstant(),
                    ) }, subject,
                )
                states.forEach { state ->
                    if (state.status == "PERMANENTLY_BLOCKED" || state.unboundAt == null) return@forEach
                    val anchor = maxOf(state.unboundAt, state.lastRevokeCompletedAt ?: state.unboundAt)
                    if (anchor.isAfter(cutoff.toInstant())) return@forEach
                    val credentials = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM apple_credentials WHERE oidc_subject = ?",
                        Int::class.java, subject,
                    ) ?: 0
                    val unresolved = jdbc.queryForObject(
                        """SELECT COUNT(*) FROM apple_revoke_outbox WHERE oidc_subject = ?
                           AND (state IN ('READY', 'RETRY', 'LEASED') OR encrypted_refresh_token IS NOT NULL)""".trimIndent(),
                        Int::class.java, subject,
                    ) ?: 0
                    if (credentials != 0 || unresolved != 0) return@forEach
                    if (state.userId == null) {
                        jdbc.update(
                            """DELETE FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ?
                               AND user_id IS NULL AND status <> 'PERMANENTLY_BLOCKED' AND unbound_at = ?""".trimIndent(),
                            state.primaryAppId, subject, Timestamp.from(state.unboundAt),
                        )
                    } else if (state.generationStartedAt != null && state.generationStartedAt.isAfter(state.unboundAt)) {
                        jdbc.update(
                            """UPDATE apple_identity_states SET unbound_at = NULL, last_revoke_completed_at = NULL,
                               reactivation_not_before = NULL,
                               last_event_at = CASE WHEN last_event_at < generation_started_at THEN NULL ELSE last_event_at END,
                               updated_at = ? WHERE primary_app_id = ? AND oidc_subject = ?
                               AND user_id = ? AND generation_started_at = ? AND unbound_at = ?""".trimIndent(),
                            Timestamp.from(now), state.primaryAppId, subject, state.userId,
                            Timestamp.from(state.generationStartedAt), Timestamp.from(state.unboundAt),
                        )
                    }
                }
            }
            processed++
        }
        transactions.executeWithoutResult {
            jdbc.update("DELETE FROM apple_notification_receipts WHERE processed_at <= ?", Timestamp.from(now.minus(RECEIPT_RETENTION)))
        }
        return processed
    }

    private data class State(
        val primaryAppId: String,
        val status: String,
        val userId: Long?,
        val generationStartedAt: Instant?,
        val unboundAt: Instant?,
        val lastRevokeCompletedAt: Instant?,
    )

    companion object {
        val SUBJECT_RETENTION: Duration = Duration.ofDays(7)
        val RECEIPT_RETENTION: Duration = Duration.ofDays(31)
    }
}
