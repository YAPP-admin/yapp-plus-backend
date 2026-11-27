package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import backend.yappplus.user.OidcProvider
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.AppleRevokePendingException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

internal enum class AppleEventOutcome { APPLIED, STALE, UNKNOWN_SUBJECT, UNSUPPORTED, DUPLICATE }

/** This adapter is inert until the public notification route and shared auth checks are enabled. */
internal class AppleAccountEventPersistence(
    private val jdbc: JdbcTemplate,
    private val identityLock: OidcIdentityLock,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val transactions = TransactionTemplate(transactionManager)

    fun process(event: VerifiedAppleAccountEvent): AppleEventOutcome = requireNotNull(transactions.execute {
        identityLock.acquire(OidcProvider.APPLE, event.subject)
        if (jdbc.queryForObject(
                "SELECT COUNT(*) FROM apple_notification_receipts WHERE jti = ?",
                Int::class.java,
                event.notificationId,
            ) != 0
        ) return@execute AppleEventOutcome.DUPLICATE

        jdbc.update(
            """INSERT INTO apple_identity_states(primary_app_id, oidc_subject)
               VALUES (?, ?) ON CONFLICT (primary_app_id, oidc_subject) DO NOTHING""".trimIndent(),
            event.primaryAppId, event.subject,
        )
        val state = jdbc.query(
            """SELECT status, last_event_at, last_auth_at, reactivation_not_before
               FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ? FOR UPDATE""".trimIndent(),
            { rs, _ -> State(rs.getString(1), rs.getTimestamp(2)?.toInstant(), rs.getTimestamp(3)?.toInstant(), rs.getTimestamp(4)?.toInstant()) },
            event.primaryAppId, event.subject,
        ).single()
        val user = jdbc.query(
            """SELECT id, created_at FROM users
               WHERE oidc_provider = 'APPLE' AND oidc_subject = ? AND deleted_at IS NULL FOR UPDATE""".trimIndent(),
            { rs, _ -> UserGeneration(rs.getLong(1), rs.getTimestamp(2).toInstant()) },
            event.subject,
        ).singleOrNull()

        val outcome = when {
            event.type == null -> AppleEventOutcome.UNSUPPORTED
            state.status == "PERMANENTLY_BLOCKED" -> AppleEventOutcome.STALE
            // A verified account deletion is an irreversible tombstone for this Apple subject.
            event.type == AppleAccountEventType.ACCOUNT_DELETED -> apply(event, user)
            event.type == AppleAccountEventType.CONSENT_REVOKED && user != null &&
                state.reactivationNotBefore != null && !event.occurredAt.isAfter(state.reactivationNotBefore) -> AppleEventOutcome.STALE
            user != null && event.occurredAt.isBefore(user.createdAt.truncatedTo(ChronoUnit.SECONDS)) -> AppleEventOutcome.STALE
            state.lastEventAt != null && event.occurredAt.isBefore(state.lastEventAt) -> AppleEventOutcome.STALE
            event.type == AppleAccountEventType.CONSENT_REVOKED &&
                state.lastAuthAt != null && event.occurredAt.isBefore(state.lastAuthAt) -> AppleEventOutcome.STALE
            user == null && event.type != AppleAccountEventType.ACCOUNT_DELETED -> AppleEventOutcome.UNKNOWN_SUBJECT
            else -> apply(event, user)
        }
        jdbc.update(
            """INSERT INTO apple_notification_receipts
               (jti, primary_app_id, oidc_subject, event_type, event_time, outcome)
               VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(),
            event.notificationId, event.primaryAppId, event.subject,
            event.type?.wireValue ?: "unsupported", Timestamp.from(event.occurredAt), outcome.name,
        )
        if (user == null && outcome in setOf(AppleEventOutcome.UNKNOWN_SUBJECT, AppleEventOutcome.UNSUPPORTED)) {
            jdbc.update(
                """DELETE FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ?
                   AND user_id IS NULL AND status = 'ACTIVE' AND unbound_at IS NULL
                   AND last_revoke_completed_at IS NULL
                   AND NOT EXISTS (SELECT 1 FROM apple_credentials WHERE oidc_subject = ?)
                   AND NOT EXISTS (SELECT 1 FROM apple_revoke_outbox WHERE oidc_subject = ?)""".trimIndent(),
                event.primaryAppId, event.subject, event.subject, event.subject,
            )
        }
        outcome
    })

    /** Called from the locked authentication decision transaction after a fresh Apple token is verified. */
    fun recordAuthentication(primaryAppId: String, subject: String, userId: Long, verifiedTokenIssuedAt: Instant) {
        check(TransactionSynchronizationManager.isActualTransactionActive()) { "Apple identity update needs a transaction." }
        require(primaryAppId.isNotBlank())
        assertRevokeClear(primaryAppId, subject, verifiedTokenIssuedAt, clock.instant())
        val user = jdbc.query(
            "SELECT created_at FROM users WHERE id = ? AND oidc_provider = 'APPLE' AND oidc_subject = ? AND deleted_at IS NULL FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1).toInstant() },
            userId, subject,
        ).singleOrNull() ?: throw AppleIdentityBlockedException()
        jdbc.update(
            """INSERT INTO apple_identity_states(primary_app_id, oidc_subject)
               VALUES (?, ?) ON CONFLICT (primary_app_id, oidc_subject) DO NOTHING""".trimIndent(),
            primaryAppId, subject,
        )
        val state = jdbc.query(
            "SELECT status, last_event_at FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ? FOR UPDATE",
            { rs, _ -> rs.getString(1) to rs.getTimestamp(2)?.toInstant() },
            primaryAppId, subject,
        ).single()
        if (state.first == "PERMANENTLY_BLOCKED" ||
            (state.first == "REVOKED" && state.second != null && !verifiedTokenIssuedAt.isAfter(state.second))
        ) throw AppleIdentityBlockedException()
        jdbc.update(
            """UPDATE apple_identity_states SET status = 'ACTIVE', user_id = ?, generation_started_at = ?,
               last_auth_at = GREATEST(COALESCE(last_auth_at, ?), ?), updated_at = ?
               WHERE primary_app_id = ? AND oidc_subject = ?""".trimIndent(),
            userId, Timestamp.from(user), Timestamp.from(verifiedTokenIssuedAt), Timestamp.from(verifiedTokenIssuedAt),
            Timestamp.from(clock.instant()), primaryAppId, subject,
        )
    }

    /** Called inside the caller's subject-locked authentication/registration transaction. */
    fun assertRevokeClear(primaryAppId: String, subject: String, verifiedTokenIssuedAt: Instant, decisionAt: Instant) {
        check(TransactionSynchronizationManager.isActualTransactionActive()) { "Apple revoke gate needs a transaction." }
        require(primaryAppId.isNotBlank())
        identityLock.acquire(OidcProvider.APPLE, subject)
        val pending = jdbc.queryForObject(
            "SELECT COUNT(*) FROM apple_revoke_outbox WHERE oidc_subject = ? AND state IN ('READY', 'RETRY', 'LEASED')",
            Int::class.java, subject,
        ) ?: 0
        if (pending > 0) throw AppleRevokePendingException()
        val cutoff = jdbc.query(
            "SELECT reactivation_not_before FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ? FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1)?.toInstant() }, primaryAppId, subject,
        ).singleOrNull()
        if (cutoff != null && (!decisionAt.isAfter(cutoff) || !verifiedTokenIssuedAt.isAfter(cutoff))) {
            throw AppleRevokePendingException()
        }
    }

    fun assertUserSessionActive(userId: Long) {
        val status = jdbc.query(
            "SELECT status FROM apple_identity_states WHERE user_id = ?",
            { rs, _ -> rs.getString(1) }, userId,
        ).firstOrNull()
        if (status != null && status != "ACTIVE") throw SessionInvalidException()
    }

    private fun apply(event: VerifiedAppleAccountEvent, user: UserGeneration?): AppleEventOutcome {
        val now = Timestamp.from(clock.instant())
        val status = when (event.type) {
            AppleAccountEventType.CONSENT_REVOKED -> "REVOKED"
            AppleAccountEventType.ACCOUNT_DELETED -> "PERMANENTLY_BLOCKED"
            else -> null
        }
        if (status != null && user != null) {
            jdbc.update("UPDATE auth_sessions SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", now, user.id)
        }
        val emailForwarding = when (event.type) {
            AppleAccountEventType.EMAIL_ENABLED -> true
            AppleAccountEventType.EMAIL_DISABLED -> false
            else -> null
        }
        jdbc.update(
            """UPDATE apple_identity_states SET status = COALESCE(?, status), last_event_at = ?,
               email_forwarding_enabled = COALESCE(?, email_forwarding_enabled),
               user_id = ?, generation_started_at = ?, updated_at = ?
               WHERE primary_app_id = ? AND oidc_subject = ?""".trimIndent(),
            status, Timestamp.from(event.occurredAt), emailForwarding, user?.id,
            user?.createdAt?.let(Timestamp::from), now, event.primaryAppId, event.subject,
        )
        return AppleEventOutcome.APPLIED
    }

    private data class State(val status: String, val lastEventAt: Instant?, val lastAuthAt: Instant?, val reactivationNotBefore: Instant?)
    private data class UserGeneration(val id: Long, val createdAt: Instant)
}

internal class AppleIdentityBlockedException : RuntimeException("Apple identity is unavailable.")
