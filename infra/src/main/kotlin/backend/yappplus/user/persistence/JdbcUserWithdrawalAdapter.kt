package backend.yappplus.user.persistence

import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserAlreadyWithdrawnException
import backend.yappplus.user.application.UserWithdrawalPort
import backend.yappplus.user.application.UserWithdrawalPersistenceException
import backend.yappplus.auth.apple.AppleCredentialPersistence
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class JdbcUserWithdrawalAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val appleCredentials: AppleCredentialPersistence? = null,
    private val settlementCleanup: backend.yappplus.afterparty.persistence.PostgresSettlementAdapter? = null,
) : UserWithdrawalPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun withdraw(userId: UserId, now: Instant) {
        try {
            requireNotNull(transactions.execute {
                backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
                val identity = jdbc.query(
                    "SELECT oidc_provider, oidc_subject FROM users WHERE id = ?",
                    { rs, _ -> rs.getString("oidc_provider") to rs.getString("oidc_subject") },
                    userId.value,
                ).singleOrNull() ?: throw UserAlreadyWithdrawnException()
                val subject = identity.second ?: throw UserAlreadyWithdrawnException()

                // The same transaction-scoped key must be acquired by OIDC issue and signup flows.
                jdbc.queryForList(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                    "${identity.first}:$subject",
                )
                val locked = jdbc.query(
                    "SELECT oidc_provider, oidc_subject, deleted_at FROM users WHERE id = ? FOR UPDATE",
                    { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getTimestamp(3)) },
                    userId.value,
                ).singleOrNull() ?: throw UserAlreadyWithdrawnException()
                if (locked.third != null || locked.first != identity.first || locked.second != subject) {
                    throw UserAlreadyWithdrawnException()
                }

                jdbc.update(
                    "DELETE FROM registration_tokens WHERE oidc_provider = ? AND oidc_subject = ?",
                    identity.first, subject,
                )
                jdbc.update(
                    "DELETE FROM oidc_mobile_handoffs WHERE oidc_provider = ? AND oidc_subject = ?",
                    identity.first, subject,
                )

                val memberships = jdbc.query(
                    "SELECT id, status, status_changed_at FROM memberships WHERE user_id = ? ORDER BY id FOR UPDATE",
                    { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()) },
                    userId.value,
                )
                val completedAt = maxOf(now, requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)).toInstant(),
                    memberships.maxOfOrNull { it.third.plusMillis(1) } ?: now)
                val completedTimestamp = Timestamp.from(completedAt)
                if (identity.first == "APPLE") {
                    (appleCredentials ?: throw UserWithdrawalPersistenceException(IllegalStateException("Apple revoke storage is unavailable.")))
                        .enqueueForUser(userId.value, subject, completedAt)
                    jdbc.update(
                        """UPDATE apple_identity_states SET user_id = NULL, generation_started_at = NULL, unbound_at = ?,
                           status = CASE WHEN status = 'PERMANENTLY_BLOCKED' THEN status ELSE 'REVOKED' END,
                           last_event_at = CASE WHEN status = 'PERMANENTLY_BLOCKED' THEN last_event_at ELSE ? END,
                           updated_at = ? WHERE oidc_subject = ?""".trimIndent(),
                        completedTimestamp, completedTimestamp, completedTimestamp, subject,
                    )
                }
                memberships.filter { it.second != "WITHDRAWN" }.forEach { (membershipId, previousStatus, _) ->
                    jdbc.update(
                        "UPDATE memberships SET status = 'WITHDRAWN', status_changed_at = ?, withdrawn_at = ?, updated_at = ? WHERE id = ?",
                        completedTimestamp, completedTimestamp, completedTimestamp, membershipId,
                    )
                    jdbc.update(
                        "INSERT INTO membership_status_histories(membership_id, previous_status, changed_status, changed_at) VALUES (?, ?, 'WITHDRAWN', ?)",
                        membershipId, previousStatus, completedTimestamp,
                    )
                }
                jdbc.update("UPDATE auth_sessions SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", completedTimestamp, userId.value)
                // Settlement jobs must be locked before deleting device rows (delivery FK key-share order).
                settlementCleanup?.withdraw(userId.value, completedAt)
                jdbc.update("DELETE FROM notification_device_registrations WHERE user_id = ?", userId.value)

                jdbc.update("UPDATE membership_applications SET applied_name = NULL, applied_phone_number = NULL WHERE user_id = ?", userId.value)
                jdbc.update(
                    """UPDATE generation_roster_entries SET name = NULL, phone_number = NULL
                       WHERE id IN (
                         SELECT roster_entry_id FROM membership_applications WHERE user_id = ? AND roster_entry_id IS NOT NULL
                         UNION
                         SELECT h.roster_entry_id FROM member_review_histories h
                         JOIN members m ON m.id = h.member_id
                         WHERE m.user_id = ? AND h.roster_entry_id IS NOT NULL
                       )""".trimIndent(),
                    userId.value, userId.value,
                )
                jdbc.update("UPDATE post_recipients SET name_at_publish = NULL WHERE user_id = ?", userId.value)
                jdbc.update(
                    """UPDATE team_attendance_photo_members pm SET user_name = NULL
                       FROM memberships m WHERE pm.membership_id = m.id AND m.user_id = ?""".trimIndent(),
                    userId.value,
                )
                jdbc.update(
                    """UPDATE users SET name = NULL, phone_number = NULL, oidc_subject = NULL,
                       oidc_email = NULL, deleted_at = ?, updated_at = ? WHERE id = ?""".trimIndent(),
                    completedTimestamp, completedTimestamp, userId.value,
                )
                true
            })
        } catch (exception: DataAccessException) {
            throw UserWithdrawalPersistenceException(exception)
        } catch (exception: TransactionException) {
            throw UserWithdrawalPersistenceException(exception)
        }
    }
}
