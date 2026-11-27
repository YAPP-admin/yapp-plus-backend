package backend.yappplus.auth.apple

import backend.yappplus.auth.persistence.OidcIdentityLock
import backend.yappplus.user.OidcProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** All association and withdrawal methods join a caller-owned identity-locked transaction. */
internal class AppleCredentialPersistence(
    private val jdbc: JdbcTemplate,
    private val cipher: AppleCredentialCipher,
    private val identityLock: OidcIdentityLock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(transactionManager)
    fun stage(
        attemptId: UUID,
        primaryAppId: String,
        subject: String,
        clientId: String,
        verifiedAuthAt: Instant,
        refreshToken: String,
        expiresAt: Instant,
    ) {
        require(verifiedAuthAt.isBefore(expiresAt))
        val encrypted = cipher.encrypt(refreshToken, clientId, subject)
        transactions.executeWithoutResult {
            identityLock.acquire(OidcProvider.APPLE, subject)
            val state = jdbc.query(
                "SELECT status, last_event_at FROM apple_identity_states WHERE primary_app_id = ? AND oidc_subject = ? FOR UPDATE",
                { rs, _ -> rs.getString(1) to rs.getTimestamp(2)?.toInstant() },
                primaryAppId, subject,
            ).singleOrNull()
            if (state?.first == "PERMANENTLY_BLOCKED" ||
                (state?.first == "REVOKED" && state.second != null && !verifiedAuthAt.isAfter(state.second))
            ) throw AppleIdentityBlockedException()
            jdbc.update(
            """INSERT INTO apple_credentials
               (attempt_id, primary_app_id, oidc_subject, client_id, verified_auth_at,
                encrypted_refresh_token, expires_at, state)
               VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')""".trimIndent(),
            attemptId, primaryAppId, subject, clientId, Timestamp.from(verifiedAuthAt),
            encrypted, Timestamp.from(expiresAt),
            )
        }
    }

    fun attach(attemptId: UUID, subject: String, userId: Long, now: Instant) {
        requireTransaction()
        identityLock.acquire(OidcProvider.APPLE, subject)
        val changed = jdbc.update(
            """UPDATE apple_credentials SET user_id = ?, state = 'ACTIVE', expires_at = NULL, updated_at = ?
               WHERE attempt_id = ? AND oidc_subject = ? AND state = 'PENDING' AND expires_at > ?""".trimIndent(),
            userId, Timestamp.from(now), attemptId, subject, Timestamp.from(now),
        )
        if (changed != 1) throw AppleCredentialAttachmentException()
    }

    fun enqueueForUser(userId: Long, subject: String, now: Instant): Int {
        requireTransaction()
        identityLock.acquire(OidcProvider.APPLE, subject)
        val count = jdbc.update(
            """INSERT INTO apple_revoke_outbox
               (id, credential_id, primary_app_id, client_id, oidc_subject, encrypted_refresh_token, next_attempt_at)
               SELECT gen_random_uuid(), attempt_id, primary_app_id, client_id, oidc_subject, encrypted_refresh_token, ?
               FROM apple_credentials WHERE user_id = ? AND oidc_subject = ? AND state = 'ACTIVE'
               ON CONFLICT (credential_id) DO NOTHING""".trimIndent(),
            Timestamp.from(now), userId, subject,
        )
        jdbc.update("DELETE FROM apple_credentials WHERE user_id = ? AND oidc_subject = ? AND state = 'ACTIVE'", userId, subject)
        return count
    }

    fun purgeExpiredPending(now: Instant, limit: Int): Int {
        requireTransaction()
        require(limit in 1..500)
        val candidates = jdbc.query(
            """SELECT attempt_id, oidc_subject FROM apple_credentials
               WHERE state = 'PENDING' AND expires_at <= ? ORDER BY expires_at
               LIMIT ?""".trimIndent(),
            { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getString(2) },
            Timestamp.from(now), limit,
        )
        var purged = 0
        candidates.forEach { (id, subject) ->
            identityLock.acquire(OidcProvider.APPLE, subject)
            val state = jdbc.query(
                "SELECT state FROM apple_credentials WHERE attempt_id = ? FOR UPDATE",
                { rs, _ -> rs.getString(1) }, id,
            ).singleOrNull()
            if (state != "PENDING") return@forEach
            purged += jdbc.update("DELETE FROM apple_credentials WHERE attempt_id = ? AND state = 'PENDING'", id)
        }
        return purged
    }

    private fun requireTransaction() {
        check(TransactionSynchronizationManager.isActualTransactionActive()) { "Apple credential update needs a transaction." }
    }
}

internal class AppleCredentialAttachmentException : RuntimeException("Apple credential cannot be attached.")
