package backend.yappplus.post.persistence

import backend.yappplus.notification.persistence.NotificationMutationGate
import backend.yappplus.notification.application.DispatchSummary
import backend.yappplus.notification.application.NotificationSafetyDecision
import backend.yappplus.notification.application.NotificationSendSafetyPort
import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.NotificationPushPayload
import backend.yappplus.notification.application.NotificationNavigationTarget
import backend.yappplus.notification.application.PushSendOutcome
import backend.yappplus.notification.crypto.NotificationTokenProtector
import backend.yappplus.post.application.PostPushDispatchPort
import backend.yappplus.post.application.PostPushInfrastructureException
import backend.yappplus.post.application.PostPushMessage
import backend.yappplus.post.application.PostPushSenderPort
import backend.yappplus.post.application.PostPushStorageException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

@Repository
internal class PostPushPersistenceAdapter(
    private val jdbc: JdbcTemplate,
    private val protector: NotificationTokenProtector,
    private val safety: NotificationSendSafetyPort,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) : PostPushDispatchPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun dispatchDue(now: Instant, limit: Int, sender: PostPushSenderPort, canStartCall: () -> Boolean): DispatchSummary =
        try { dispatchDueInternal(now, limit, sender, canStartCall) }
        catch (error: DataAccessException) { throw PostPushStorageException(error) }
        catch (error: TransactionException) { throw PostPushStorageException(error) }

    private fun dispatchDueInternal(now: Instant, limit: Int, sender: PostPushSenderPort, canStartCall: () -> Boolean): DispatchSummary {
        val preparedSafety = safety.prepare()
        var resolved = 0
        var blocked = 0
        for (index in 0 until 10) {
            when (resolveOne(now,preparedSafety)) {
                Resolution.READY -> resolved++
                Resolution.BLOCKED -> { resolved++; blocked++ }
                null -> break
            }
        }
        var processed = 0
        var failures = 0
        var recovered = 0
        while (processed < limit && canStartCall()) {
            val delivery = claimOne(clock.instant()) ?: break
            processed++
            if (delivery.recovered) recovered++
            val recipientIds = jdbc.query("SELECT user_id FROM post_push_recipients WHERE job_id=?",
                { rs, _ -> rs.getLong(1) }, delivery.jobId).toSet()
            if (preparedSafety.inspectRecipients(recipientIds) == NotificationSafetyDecision.BLOCKED) {
                blockJob(delivery.jobId, clock.instant())
                blocked++
                continue
            }
            if (!isClaimStillValid(delivery)) {
                cancelInvalidClaim(delivery, clock.instant())
                continue
            }
            if (!canStartCall()) {
                releaseUnsentClaim(delivery, clock.instant())
                break
            }
            val outcome = try {
                sender.sendPostWithRetryAfter(PostPushMessage(delivery.postId, delivery.id, delivery.title,
                    protector.decrypt(delivery.tokenCiphertext), delivery.payload))
            } catch (error: RuntimeException) {
                throw PostPushInfrastructureException(error)
            }
            if (saveResult(delivery, outcome, clock.instant())) failures++
        }
        finalizeJobs(clock.instant())
        val pending = jdbc.queryForObject("SELECT COUNT(*) FROM post_push_deliveries WHERE status IN ('PENDING','CLAIMED','RETRY_PENDING')", Long::class.java) ?: 0
        val overdue = jdbc.queryForObject("""SELECT COUNT(*) FROM post_push_jobs WHERE status IN ('QUEUED','SENDING','RETRY_PENDING')
            AND created_at < ?""".trimIndent(), Long::class.java, Timestamp.from(now.minusSeconds(300))) ?: 0
        val oldest = jdbc.queryForObject("SELECT MIN(created_at) FROM post_push_jobs WHERE status IN ('QUEUED','SENDING','RETRY_PENDING')", Timestamp::class.java)
        return DispatchSummary(processed, overdue, resolved, failures, pending,
            oldest?.toInstant()?.let { (now.epochSecond - it.epochSecond).coerceAtLeast(0) } ?: 0, recovered, blocked)
    }

    private enum class Resolution { READY, BLOCKED }

    private fun resolveOne(now: Instant, preparedSafety: NotificationSendSafetyPort): Resolution? = transactions.execute {
            NotificationMutationGate.worker(jdbc)
        val job = jdbc.query("""SELECT j.id FROM post_push_jobs j JOIN posts p ON p.id=j.post_id
            WHERE j.status='QUEUED' AND p.deleted_at IS NULL ORDER BY j.created_at,j.id
            FOR UPDATE OF j SKIP LOCKED LIMIT 1""".trimIndent(), { rs, _ -> rs.getLong(1) }).singleOrNull() ?: return@execute null
        val recipients = jdbc.query("SELECT user_id FROM post_push_recipients WHERE job_id=?", { rs, _ -> rs.getLong(1) }, job).toSet()
        if (safety.inspectRecipients(recipients) == NotificationSafetyDecision.BLOCKED) {
            jdbc.update("UPDATE post_push_jobs SET status='FAILED',failure_reason='DEV_SEND_SAFETY_BLOCKED',finalized_at=? WHERE id=?",
                Timestamp.from(now), job)
            return@execute Resolution.BLOCKED
        }
        jdbc.update("UPDATE post_push_jobs SET status='SENDING',first_attempt_at=COALESCE(first_attempt_at,?) WHERE id=?",
            Timestamp.from(now), job)
        jdbc.update("""INSERT INTO post_push_deliveries(job_id,user_id,registration_id,status,next_attempt_at,created_at)
            SELECT ?,pr.user_id,d.id,'PENDING',?,? FROM post_push_recipients pr
            JOIN notification_device_registrations d ON d.user_id=pr.user_id
            JOIN auth_sessions s ON s.session_id=d.session_id AND s.user_id=d.user_id
                AND s.revoked_at IS NULL AND s.refresh_expires_at>?
            JOIN post_push_jobs j ON j.id=pr.job_id JOIN posts p ON p.id=j.post_id
            WHERE pr.job_id=? AND ${PostAccessSql.visible("p", "pr.user_id")}
            ON CONFLICT (job_id,registration_id) DO NOTHING""".trimIndent(), job, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), job)
        val count = jdbc.queryForObject("SELECT COUNT(*) FROM post_push_deliveries WHERE job_id=?", Int::class.java, job) ?: 0
        jdbc.update("UPDATE post_push_jobs SET device_count=? WHERE id=?", count, job)
        if (count == 0) jdbc.update("UPDATE post_push_jobs SET status='NO_DEVICES',finalized_at=? WHERE id=?", Timestamp.from(now), job)
        Resolution.READY
    }

    private data class Claimed(
        val id: Long, val jobId: Long, val postId: Long, val title: String, val tokenCiphertext: ByteArray,
        val owner: UUID, val attempts: Int, val firstAttemptAt: Instant, val recovered: Boolean,
        val registrationId: Long, val tokenDigest: String, val registrationVersion: Long,
        val payload: NotificationPushPayload?,
    )

    private fun claimOne(now: Instant): Claimed? = transactions.execute {
            NotificationMutationGate.worker(jdbc)
        jdbc.update("""UPDATE post_push_deliveries d SET status='FAILED',failed_at=?,lease_owner=NULL,lease_until=NULL,
            next_attempt_at=NULL,last_error_code='LEASE_EXPIRED_RETRY_LIMIT'
            FROM post_push_jobs j WHERE j.id=d.job_id AND d.status='CLAIMED' AND d.lease_until<=?
              AND (d.attempts>=6 OR j.first_attempt_at<=?)""".trimIndent(),
            Timestamp.from(now), Timestamp.from(now), Timestamp.from(now.minusSeconds(3600)))
        jdbc.update("""UPDATE post_push_delivery_attempts a SET result_at=?,result='LEASE_EXPIRED_RETRY_LIMIT'
            FROM post_push_deliveries d WHERE a.delivery_id=d.id AND a.result_at IS NULL
              AND d.status='FAILED' AND d.last_error_code='LEASE_EXPIRED_RETRY_LIMIT'""".trimIndent(), Timestamp.from(now))
        jdbc.update("""UPDATE post_push_deliveries SET status='CANCELED',lease_owner=NULL,lease_until=NULL
            WHERE status='CLAIMED' AND cancellation_requested_at IS NOT NULL AND lease_until<=?""".trimIndent(), Timestamp.from(now))
        jdbc.update("""UPDATE post_push_deliveries d SET status='CANCELED',next_attempt_at=NULL,
            lease_owner=NULL,lease_until=NULL,cancellation_requested_at=COALESCE(d.cancellation_requested_at,?)
            WHERE d.status IN ('PENDING','RETRY_PENDING','CLAIMED')
              AND (d.status<>'CLAIMED' OR d.lease_until<=?)
              AND NOT EXISTS (SELECT 1 FROM post_push_jobs j JOIN posts p ON p.id=j.post_id
                  JOIN notification_device_registrations r ON r.id=d.registration_id AND r.user_id=d.user_id
                  JOIN auth_sessions s ON s.session_id=r.session_id AND s.user_id=r.user_id
                      AND s.revoked_at IS NULL AND s.refresh_expires_at>?
                  WHERE j.id=d.job_id AND j.status IN ('SENDING','RETRY_PENDING')
                    AND ${PostAccessSql.visible("p", "d.user_id")})""".trimIndent(),
            Timestamp.from(now), Timestamp.from(now), Timestamp.from(now))
        val owner = UUID.randomUUID()
        val candidate = jdbc.query("""SELECT d.id,d.job_id,j.post_id,j.title_at_publish,r.token_ciphertext,d.attempts,
            j.first_attempt_at,d.status,r.id,r.token_digest,r.registration_version,j.push_heading_at_publish,j.push_body_at_publish
            FROM post_push_deliveries d JOIN post_push_jobs j ON j.id=d.job_id
            JOIN posts p ON p.id=j.post_id JOIN post_push_recipients pr ON pr.job_id=d.job_id AND pr.user_id=d.user_id
            JOIN notification_device_registrations r ON r.id=d.registration_id AND r.user_id=d.user_id
            JOIN auth_sessions s ON s.session_id=r.session_id AND s.user_id=r.user_id
                AND s.revoked_at IS NULL AND s.refresh_expires_at>?
            WHERE j.status IN ('SENDING','RETRY_PENDING') AND d.cancellation_requested_at IS NULL
              AND ${PostAccessSql.visible("p", "pr.user_id")}
              AND ((d.status IN ('PENDING','RETRY_PENDING') AND d.next_attempt_at<=?)
                   OR (d.status='CLAIMED' AND d.lease_until<=?))
            ORDER BY d.next_attempt_at,d.id FOR UPDATE OF d SKIP LOCKED LIMIT 1""".trimIndent(),
            { rs, _ -> Claimed(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getBytes(5), owner,
                rs.getInt(6)+1, rs.getTimestamp(7)?.toInstant() ?: now, rs.getString(8)=="CLAIMED", rs.getLong(9),
                rs.getString(10), rs.getLong(11), rs.getString(12)?.let { NotificationPushPayload(it, rs.getString(13), NotificationNavigationTarget.POST_DETAIL) }) }, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now)).singleOrNull()
            ?: return@execute null
        jdbc.update("""UPDATE post_push_deliveries SET status='CLAIMED',attempts=?,lease_owner=?,lease_until=? WHERE id=?""".trimIndent(),
            candidate.attempts, owner, Timestamp.from(now.plusSeconds(300)), candidate.id)
        jdbc.update("INSERT INTO post_push_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at) VALUES (?,?,?,?)",
            candidate.id, candidate.attempts, owner, Timestamp.from(now))
        candidate
    }

    private fun isClaimStillValid(d: Claimed): Boolean = jdbc.query("""SELECT d.id FROM post_push_deliveries d
        JOIN post_push_jobs j ON j.id=d.job_id JOIN posts p ON p.id=j.post_id
        JOIN post_push_recipients pr ON pr.job_id=d.job_id AND pr.user_id=d.user_id
        JOIN notification_device_registrations r ON r.id=d.registration_id AND r.user_id=d.user_id
        JOIN auth_sessions s ON s.session_id=r.session_id AND s.user_id=r.user_id
            AND s.revoked_at IS NULL AND s.refresh_expires_at>?
        WHERE d.id=? AND d.status='CLAIMED' AND d.lease_owner=? AND d.cancellation_requested_at IS NULL
          AND j.status IN ('SENDING','RETRY_PENDING') AND ${PostAccessSql.visible("p", "pr.user_id")}
          AND r.token_digest=? AND r.registration_version=?""".trimIndent(), { rs, _ -> rs.getLong(1) },
        Timestamp.from(clock.instant()), d.id, d.owner, d.tokenDigest, d.registrationVersion).isNotEmpty()

    private fun cancelInvalidClaim(d: Claimed, now: Instant) {
        transactions.execute {
            NotificationMutationGate.worker(jdbc)
            jdbc.update("""UPDATE post_push_deliveries SET status='CANCELED',lease_owner=NULL,lease_until=NULL,
                cancellation_requested_at=COALESCE(cancellation_requested_at,?) WHERE id=? AND lease_owner=?""".trimIndent(),
                Timestamp.from(now), d.id, d.owner)
            jdbc.update("""UPDATE post_push_delivery_attempts SET result_at=?,result='CANCELED'
                WHERE delivery_id=? AND attempt_number=? AND lease_owner=? AND result_at IS NULL""".trimIndent(),
                Timestamp.from(now), d.id, d.attempts, d.owner)
        }
    }

    private fun releaseUnsentClaim(d: Claimed, now: Instant) {
        transactions.execute {
            NotificationMutationGate.worker(jdbc)
            jdbc.update("""UPDATE post_push_deliveries SET
                status=CASE WHEN cancellation_requested_at IS NULL THEN 'RETRY_PENDING' ELSE 'CANCELED' END,
                attempts=attempts-1,
                next_attempt_at=CASE WHEN cancellation_requested_at IS NULL THEN ?::timestamptz ELSE NULL END,
                lease_owner=NULL,lease_until=NULL WHERE id=? AND lease_owner=?""".trimIndent(),
                Timestamp.from(now), d.id, d.owner)
            jdbc.update("DELETE FROM post_push_delivery_attempts WHERE delivery_id=? AND attempt_number=? AND lease_owner=? AND result_at IS NULL",
                d.id, d.attempts, d.owner)
        }
    }

    private fun blockJob(jobId: Long, now: Instant) {
        transactions.execute {
            NotificationMutationGate.worker(jdbc)
            jdbc.update("UPDATE post_push_jobs SET status='FAILED',failure_reason='DEV_SEND_SAFETY_BLOCKED',finalized_at=? WHERE id=? AND status IN ('SENDING','RETRY_PENDING')",
                Timestamp.from(now), jobId)
            jdbc.update("UPDATE post_push_deliveries SET status='FAILED',failed_at=?,lease_owner=NULL,lease_until=NULL,next_attempt_at=NULL WHERE job_id=? AND status IN ('PENDING','RETRY_PENDING')",
                Timestamp.from(now), jobId)
            jdbc.update("UPDATE post_push_deliveries SET cancellation_requested_at=? WHERE job_id=? AND status='CLAIMED'",
                Timestamp.from(now), jobId)
        }
    }

    private fun saveResult(d: Claimed, outcome: PushSendOutcome, now: Instant): Boolean = transactions.execute {
            NotificationMutationGate.worker(jdbc)
        // DELETE locks post, then job, then delivery. Lock the job before writing the delivery too.
        jdbc.queryForObject("SELECT id FROM post_push_jobs WHERE id=? FOR UPDATE", Long::class.java, d.jobId)
        val deleted = jdbc.queryForObject("SELECT p.deleted_at IS NOT NULL FROM post_push_jobs j JOIN posts p ON p.id=j.post_id WHERE j.id=?",
            Boolean::class.java, d.jobId) ?: true
        val delay = maxOf((10L shl (d.attempts-1)).coerceAtMost(600) + ThreadLocalRandom.current().nextLong(6),
            outcome.retryAfterSeconds ?: 0)
        val status = when (outcome.result) {
            PushResult.ACCEPTED -> "ACCEPTED"
            PushResult.INVALID_REGISTRATION, PushResult.PERMANENT_FAILURE -> "FAILED"
            PushResult.RETRYABLE_FAILURE -> if (deleted || d.attempts >= 6 || !now.plusSeconds(delay).isBefore(d.firstAttemptAt.plusSeconds(3600)))
                "FAILED" else "RETRY_PENDING"
        }
        val updated = jdbc.update("""UPDATE post_push_deliveries SET
            status=CASE WHEN cancellation_requested_at IS NOT NULL AND ?='RETRY_PENDING' THEN 'CANCELED' ELSE ? END,
            next_attempt_at=CASE WHEN cancellation_requested_at IS NOT NULL THEN NULL ELSE ?::timestamptz END,
            lease_owner=NULL,lease_until=NULL,
            accepted_at=?,failed_at=?,last_error_code=? WHERE id=? AND lease_owner=?""".trimIndent(), status, status,
            if (status=="RETRY_PENDING") Timestamp.from(now.plusSeconds(delay)) else null,
            if (status=="ACCEPTED") Timestamp.from(now) else null,
            if (status=="FAILED") Timestamp.from(now) else null, outcome.result.name, d.id, d.owner)
        if (updated != 1) return@execute false
        jdbc.update("""UPDATE post_push_delivery_attempts SET result_at=?,result=?,retry_after_seconds=?
            WHERE delivery_id=? AND attempt_number=? AND lease_owner=?""".trimIndent(), Timestamp.from(now), outcome.result.name,
            outcome.retryAfterSeconds, d.id, d.attempts, d.owner)
        if (outcome.result == PushResult.INVALID_REGISTRATION) jdbc.update("""DELETE FROM notification_device_registrations
            WHERE id=? AND token_digest=? AND registration_version=?""".trimIndent(), d.registrationId, d.tokenDigest, d.registrationVersion)
        jdbc.update("""UPDATE post_push_jobs SET accepted_count=(SELECT COUNT(*) FROM post_push_deliveries WHERE job_id=? AND status='ACCEPTED'),
            failed_count=(SELECT COUNT(*) FROM post_push_deliveries WHERE job_id=? AND status IN ('FAILED','CANCELED')) WHERE id=?""".trimIndent(),
            d.jobId, d.jobId, d.jobId)
        status=="FAILED"
    }

    private fun finalizeJobs(now: Instant) {
        val ids = jdbc.query("SELECT id FROM post_push_jobs WHERE status IN ('SENDING','RETRY_PENDING')", { rs, _ -> rs.getLong(1) })
        ids.forEach { id -> transactions.execute {
            NotificationMutationGate.worker(jdbc)
            val current = jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=? FOR UPDATE", String::class.java, id)
            if (current !in setOf("SENDING","RETRY_PENDING")) return@execute
            val counts = jdbc.query("""SELECT COUNT(*),COUNT(*) FILTER(WHERE status='ACCEPTED'),
                COUNT(*) FILTER(WHERE status IN ('FAILED','CANCELED')) FROM post_push_deliveries WHERE job_id=?""".trimIndent(),
                { rs, _ -> Triple(rs.getInt(1),rs.getInt(2),rs.getInt(3)) }, id).single()
            val status = if (counts.first > counts.second + counts.third) "RETRY_PENDING" else when {
                counts.second > 0 && counts.third > 0 -> "PARTIALLY_FAILED"
                counts.second > 0 -> "COMPLETED"
                else -> "FAILED"
            }
            jdbc.update("UPDATE post_push_jobs SET status=?,accepted_count=?,failed_count=?,finalized_at=? WHERE id=?", status,
                counts.second, counts.third, if (status=="RETRY_PENDING") null else Timestamp.from(now), id)
        } }
    }
}
