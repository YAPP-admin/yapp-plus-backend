package backend.yappplus.notification.persistence

import backend.yappplus.notification.NotificationAudience
import backend.yappplus.notification.NotificationDraft
import backend.yappplus.notification.NotificationStatus
import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.NotificationTargetRole
import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.NotificationTokenProtector
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.dao.DataAccessException
import software.amazon.awssdk.core.exception.SdkException
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.security.GeneralSecurityException
import java.io.IOException
import java.sql.Timestamp
import java.time.Instant
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

@Repository
class NotificationPersistenceAdapter(
    private val jdbc: JdbcTemplate,
    private val protector: NotificationTokenProtector,
    private val safety: NotificationSendSafetyPort,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) : NotificationPort {
    private val transactions = TransactionTemplate(transactionManager)
    private val reminders = SessionReminderJobPlanner(jdbc)
    private val settlements = SettlementNotificationPlanner(jdbc,transactionManager)

    override fun create(staffId: Long, idempotencyKey: String, draft: NotificationDraft): CreatedNotification = guarded {
        requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", { _, _ -> Unit },
                "notification:$staffId:$idempotencyKey")
            val fingerprint = fingerprint(draft)
            val prior = jdbc.query("SELECT id, request_fingerprint, status, scheduled_at FROM notification_jobs WHERE staff_id = ? AND idempotency_key = ?",
                { rs, _ -> Triple(rs.getLong(1), rs.getString(2), CreatedNotification(rs.getLong(1), NotificationStatus.valueOf(rs.getString(3)), rs.getTimestamp(4)?.toInstant())) }, staffId, idempotencyKey).singleOrNull()
            if (prior != null) {
                if (prior.second != fingerprint) throw NotificationIdempotencyConflictException()
                return@execute prior.third
            }
            val push = NotificationPushPolicy.general(draft.content.value)
            val id = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,target_position,status,scheduled_at,created_at,push_title,push_body,navigation_target)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""".trimIndent(), Long::class.java,
                staffId, idempotencyKey, fingerprint, draft.content.value, draft.audience.role.name,
                draft.audience.position?.name, draft.initialStatus.name, draft.scheduledAt?.let(Timestamp::from), Timestamp.from(draft.createdAt), push.title, push.body, push.navigationTarget.name)!!
            history(id, draft.initialStatus, draft.createdAt)
            CreatedNotification(id, draft.initialStatus, draft.scheduledAt)
        })
    }

    override fun cancel(id: Long, now: Instant): CancelResult = guarded { requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
        val status = jdbc.query("SELECT status FROM notification_jobs WHERE id = ? AND source='GENERAL' FOR UPDATE", { rs, _ -> rs.getString(1) }, id).singleOrNull()
            ?: return@execute CancelResult.NOT_FOUND
        when (status) {
            "CANCELED" -> CancelResult.ALREADY_CANCELED
            "SCHEDULED" -> {
                jdbc.update("UPDATE notification_jobs SET status = 'CANCELED', finalized_at = ? WHERE id = ?", Timestamp.from(now), id)
                history(id, NotificationStatus.CANCELED, now)
                CancelResult.CANCELED
            }
            else -> CancelResult.CONFLICT
        }
    }) }

    override fun registerDevice(command: DeviceRegistrationCommand, now: Instant) = guarded {
        preflightSession(command.userId,command.sessionId,now)
        val installation = protector.digest(command.installationId)
        val token = protector.digest(command.registrationToken)
        val fidCipher = protector.encrypt(command.installationId)
        val tokenCipher = protector.encrypt(command.registrationToken)
        requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
            lockValidSession(command.userId, command.sessionId, now)
            val prior = jdbc.query("""SELECT id, platform, user_id FROM notification_device_registrations
                WHERE installation_digest IN (?, ?) OR previous_installation_digest IN (?, ?) FOR UPDATE""".trimIndent(),
                { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getLong(3)) }, installation.current,
                installation.previous ?: installation.current, installation.current, installation.previous ?: installation.current).firstOrNull()
            val otherToken = jdbc.query("""SELECT id FROM notification_device_registrations
                WHERE token_digest IN (?, ?) OR previous_token_digest IN (?, ?) FOR UPDATE""".trimIndent(),
                { rs, _ -> rs.getLong(1) }, token.current, token.previous ?: token.current,
                token.current, token.previous ?: token.current).firstOrNull()
            if (otherToken != null && otherToken != prior?.first) throw NotificationDeviceConflictException()
            if (prior != null && prior.second != command.platform.name) throw NotificationDeviceConflictException()
            if (prior != null && prior.third != command.userId) {
                jdbc.update("DELETE FROM notification_device_registrations WHERE id=?", prior.first)
            }
            if (prior == null || prior.third != command.userId) {
                jdbc.update("""INSERT INTO notification_device_registrations
                    (user_id,session_id,installation_digest,previous_installation_digest,token_digest,previous_token_digest,installation_ciphertext,token_ciphertext,platform,updated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?)""".trimIndent(), command.userId, command.sessionId, installation.current,
                    installation.previous, token.current, token.previous, fidCipher, tokenCipher, command.platform.name, Timestamp.from(now))
            } else {
                jdbc.update("""UPDATE notification_device_registrations SET user_id=?,session_id=?,installation_digest=?,previous_installation_digest=?,
                    token_digest=?,previous_token_digest=?,installation_ciphertext=?,token_ciphertext=?,updated_at=?,
                    registration_version=registration_version+1 WHERE id=?""".trimIndent(),
                    command.userId, command.sessionId, installation.current, installation.previous, token.current, token.previous,
                    fidCipher, tokenCipher, Timestamp.from(now), prior.first)
            }
            true
        })
        Unit
    }

    override fun removeDevice(userId: Long, sessionId: UUID, installationId: String) = guarded {
        preflightSession(userId,sessionId,clock.instant())
        val digest = protector.digest(installationId)
        requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
            lockValidSession(userId, sessionId, Instant.now())
            jdbc.update("""DELETE FROM notification_device_registrations WHERE user_id=? AND session_id=?
                AND (installation_digest IN (?,?) OR previous_installation_digest IN (?,?))""".trimIndent(),
                userId, sessionId, digest.current, digest.previous ?: digest.current, digest.current, digest.previous ?: digest.current)
            true
        })
        Unit
    }

    override fun dispatchDue(now: Instant, limit: Int, sender: PushSenderPort): DispatchSummary = guarded {
        check(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) { "Dispatch cannot join an actor transaction." }
        transactions.executeWithoutResult {
            NotificationMutationGate.worker(jdbc)
            reminders.reconcile(now) }
        settlements.reconcile(now)
        val preparedSafety = safety.prepare()
        var resolved = 0
        var safetyBlocked = 0
        for (index in 0 until 10) {
            val resolution = resolveOneDue(now,preparedSafety) ?: break
            resolved++
            if (resolution == Resolution.BLOCKED) safetyBlocked++
        }
        val claimed = claimDeliveries(now, limit)
        var finalFailures = 0
        val recipientsByJob = mutableMapOf<Long, Set<Long>>()
        val blockedJobs = mutableSetOf<Long>()
        claimed.forEach { delivery ->
            if (delivery.jobId in blockedJobs) return@forEach
            val recipients = recipientsByJob.getOrPut(delivery.jobId) {
                jdbc.query("SELECT user_id FROM notification_recipients WHERE job_id=?", { rs, _ -> rs.getLong(1) }, delivery.jobId).toSet()
            }
            if (preparedSafety.inspectRecipients(recipients) == NotificationSafetyDecision.BLOCKED) {
                if (blockClaimedJobForSafety(delivery.jobId)) safetyBlocked++
                blockedJobs += delivery.jobId
                return@forEach
            }
            val registrationToken = try { protector.decrypt(delivery.tokenCiphertext) }
            catch (error: RuntimeException) {
                saveResult(delivery,PushSendOutcome(PushResult.RETRYABLE_FAILURE),clock.instant())
                return@forEach
            }
            // Token decryption may call KMS: every eligibility/version guard belongs after it.
            if (!isClaimStillValid(delivery)) {
                if (delivery.settlementId != null) skipClaim(delivery)
                return@forEach
            }
            if (delivery.settlementId != null && !settlements.current(delivery.jobId, delivery.financialVersion)) {
                if (settlements.currentVersion(delivery.jobId) == null) skipClaim(delivery) else releaseStaleSettlementClaim(delivery)
                return@forEach
            }
            if (delivery.reminderKind != null && reminders.eligibleUsers(delivery.jobId, clock.instant(), delivery.userId).isEmpty()) {
                skipClaim(delivery)
                return@forEach
            }
            val result = runCatching {
                sender.sendWithRetryAfter(PushMessage(delivery.jobId, delivery.content, registrationToken, delivery.sessionId, delivery.reminderKind, delivery.validUntil,
                    delivery.title, delivery.settlementId, delivery.afterpartyId, delivery.settlementKind, delivery.payload))
            }.getOrDefault(PushSendOutcome(PushResult.RETRYABLE_FAILURE))
            if (saveResult(delivery, result, clock.instant())) finalFailures++
        }
        finalizeJobs(clock.instant())
        val overdue = jdbc.queryForObject("""SELECT COUNT(*) FROM notification_jobs WHERE status IN ('SCHEDULED','QUEUED','SENDING','RETRY_PENDING')
            AND COALESCE(scheduled_at,created_at) < ?""".trimIndent(), Long::class.java, Timestamp.from(now.minusSeconds(300))) ?: 0
        val pending = jdbc.queryForObject("SELECT COUNT(*) FROM notification_deliveries WHERE status IN ('PENDING','CLAIMED','RETRY_PENDING')", Long::class.java) ?: 0
        val oldest = jdbc.queryForObject("""SELECT MIN(COALESCE(scheduled_at,created_at)) FROM notification_jobs
            WHERE status IN ('SCHEDULED','QUEUED','SENDING','RETRY_PENDING')""".trimIndent(), Timestamp::class.java)
        DispatchSummary(claimed.size, overdue, resolved, finalFailures, pending,
            oldest?.toInstant()?.let { (now.epochSecond - it.epochSecond).coerceAtLeast(0) } ?: 0,
            claimed.count { it.recovered }, safetyBlocked)
    }

    private enum class Resolution { READY, BLOCKED }
    private data class DueJob(val id: Long, val role: NotificationTargetRole, val position: String?, val source: String)

    private fun resolveOneDue(now: Instant, preparedSafety: NotificationSendSafetyPort): Resolution? = transactions.execute {
            NotificationMutationGate.worker(jdbc)
        val job = jdbc.query("""SELECT id,target_role,target_position,source FROM notification_jobs
            WHERE ${NotificationJobSupport.sql()} AND status IN ('SCHEDULED','QUEUED') AND COALESCE(scheduled_at,created_at) <= ?
            ORDER BY COALESCE(scheduled_at,created_at),id FOR UPDATE SKIP LOCKED LIMIT 1""".trimIndent(),
            { rs, _ -> DueJob(rs.getLong(1), NotificationTargetRole.valueOf(rs.getString(2)), rs.getString(3), rs.getString(4)) }, Timestamp.from(now)).singleOrNull()
            ?: return@execute null
        val (jobId, role, position, source) = job
        val resolvedAt = clock.instant()
        if ((source == "SESSION_REMINDER" && !reminders.isCurrent(jobId, resolvedAt)) || (source == "SETTLEMENT" && !settlements.current(jobId))) {
            jdbc.update("UPDATE notification_jobs SET status='CANCELED',finalized_at=?,failure_reason='REMINDER_UNAVAILABLE' WHERE id=?", Timestamp.from(resolvedAt), jobId)
            history(jobId, NotificationStatus.CANCELED, resolvedAt)
            return@execute Resolution.READY
        }
        jdbc.update("UPDATE notification_jobs SET status='SENDING',recipients_resolved_at=? WHERE id=?", Timestamp.from(resolvedAt), jobId)
        history(jobId, NotificationStatus.SENDING, resolvedAt)
        val today = LocalDate.ofInstant(now, ZoneId.of("Asia/Seoul"))
        if (source == "SETTLEMENT") {
            settlements.directUser(jobId)?.let { userId ->
                jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) ON CONFLICT(job_id,user_id) DO NOTHING",jobId,userId,Timestamp.from(resolvedAt))
            }
        } else if (source == "SESSION_REMINDER") {
            reminders.eligibleUsers(jobId, resolvedAt).forEach { userId ->
                jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) ON CONFLICT(job_id,user_id) DO NOTHING", jobId, userId, Timestamp.from(resolvedAt))
            }
        } else if (source == "GENERAL") {
        jdbc.update("""INSERT INTO notification_recipients(job_id,user_id,created_at)
            SELECT DISTINCT ?::bigint,u.id,?::timestamptz FROM users u JOIN members member ON member.user_id=u.id
            WHERE u.deleted_at IS NULL AND member.review_status='APPROVED'
              AND (NOT EXISTS (SELECT 1 FROM memberships any_membership WHERE any_membership.user_id=u.id)
                   OR EXISTS (SELECT 1 FROM memberships active WHERE active.user_id=u.id AND active.status<>'WITHDRAWN'))
              AND ((?::text='ALL_USERS' AND (?::text IS NULL OR EXISTS (
                    SELECT 1 FROM memberships m WHERE m.user_id=u.id AND m.status<>'WITHDRAWN' AND m.position=?::text)))
                   OR (?::text<>'ALL_USERS' AND EXISTS (
                    SELECT 1 FROM memberships m JOIN generations g ON g.id=m.generation_id
                    WHERE m.user_id=u.id AND m.status<>'WITHDRAWN' AND (?::text IS NULL OR m.position=?::text)
                      AND ((?::text='PLAYER' AND m.status='PLAYER' AND g.activity_started_at<=?::date AND g.activity_ended_at>=?::date)
                           OR (?::text='OB_AND_PLAYER' AND m.status IN ('OB','PLAYER'))
                           OR (?::text='COMPLETED_MEMBER' AND m.status='COMPLETED_MEMBER')))))""".trimIndent(),
            jobId, Timestamp.from(resolvedAt), role.name, position, position, role.name, position, position,
            role.name, today, today, role.name, role.name)
        }
        val recipientIds = jdbc.query("SELECT user_id FROM notification_recipients WHERE job_id=?", { rs, _ -> rs.getLong(1) }, jobId).toSet()
        if (recipientIds.isNotEmpty() && preparedSafety.inspectRecipients(recipientIds) == NotificationSafetyDecision.BLOCKED) {
            val blockedAt = clock.instant()
            jdbc.update("""UPDATE notification_jobs SET status='FAILED',recipient_count=?,failure_reason='DEV_SEND_SAFETY_BLOCKED',
                finalized_at=? WHERE id=?""".trimIndent(), recipientIds.size, Timestamp.from(blockedAt), jobId)
            history(jobId, NotificationStatus.FAILED, blockedAt)
            return@execute Resolution.BLOCKED
        }
        jdbc.update("""INSERT INTO notification_deliveries(job_id,recipient_id,registration_id,status,next_attempt_at,created_at)
            SELECT ?,r.id,d.id,'PENDING',?,? FROM notification_recipients r
            JOIN notification_device_registrations d ON d.user_id=r.user_id
            JOIN auth_sessions s ON s.session_id=d.session_id AND s.revoked_at IS NULL AND s.refresh_expires_at>?
            WHERE r.job_id=?""".trimIndent(), jobId, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), jobId)
        val recipients = jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE job_id=?", Int::class.java, jobId) ?: 0
        val devices = jdbc.queryForObject("SELECT COUNT(*) FROM notification_deliveries WHERE job_id=?", Int::class.java, jobId) ?: 0
        jdbc.update("UPDATE notification_jobs SET recipient_count=?,device_count=? WHERE id=?", recipients, devices, jobId)
        if (recipients == 0 || devices == 0) {
            val status = if (recipients == 0) NotificationStatus.NO_RECIPIENTS else NotificationStatus.NO_DEVICES
            val finalizedAt = clock.instant()
            jdbc.update("UPDATE notification_jobs SET status=?,finalized_at=? WHERE id=?", status.name, Timestamp.from(finalizedAt), jobId)
            history(jobId, status, finalizedAt)
        }
        Resolution.READY
    }

    private data class ClaimedDelivery(val id: Long, val jobId: Long, val content: String, val tokenCiphertext: ByteArray,
                                       val owner: UUID, val attempts: Int, val firstAttemptAt: Instant, val recovered: Boolean,
                                       val registrationId: Long, val tokenDigest: String, val registrationVersion: Long,
                                       val userId: Long, val sessionId: Long?, val reminderKind: SessionReminderKind?, val validUntil: Instant?,
                                       val title: String?, val settlementId: Long?, val afterpartyId: Long?, val settlementKind: String?, val financialVersion: Long?, val payload: NotificationPushPayload?)

    private fun isClaimStillValid(delivery: ClaimedDelivery): Boolean = jdbc.query("""SELECT d.id FROM notification_deliveries d
        JOIN notification_jobs j ON j.id=d.job_id
        JOIN notification_recipients recipient ON recipient.id=d.recipient_id
        JOIN notification_device_registrations r ON r.id=d.registration_id
        JOIN auth_sessions s ON s.session_id=r.session_id AND s.revoked_at IS NULL AND s.refresh_expires_at>?
        WHERE ${NotificationJobSupport.sql("j")} AND d.id=? AND d.status='CLAIMED' AND d.lease_owner=? AND j.status IN ('SENDING','RETRY_PENDING')
          AND recipient.user_id=r.user_id AND r.token_digest=? AND r.registration_version=?""".trimIndent(), { rs, _ -> rs.getLong(1) },
        Timestamp.from(clock.instant()), delivery.id, delivery.owner, delivery.tokenDigest, delivery.registrationVersion).isNotEmpty()

    private fun blockClaimedJobForSafety(jobId: Long): Boolean = requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
        val status = jdbc.query("SELECT status FROM notification_jobs WHERE id=? AND ${NotificationJobSupport.sql()} FOR UPDATE", { rs, _ -> rs.getString(1) }, jobId).singleOrNull() ?: return@execute false
        if (status !in setOf("SENDING", "RETRY_PENDING")) return@execute false
        val blockedAt = clock.instant()
        jdbc.update("""UPDATE notification_deliveries SET status='FAILED',failed_at=?,last_error_code='DEV_SEND_SAFETY_BLOCKED',
            next_attempt_at=NULL,lease_owner=NULL,lease_until=NULL
            WHERE job_id=? AND status IN ('PENDING','RETRY_PENDING','CLAIMED')""".trimIndent(), Timestamp.from(blockedAt), jobId)
        jdbc.update("""UPDATE notification_delivery_attempts SET result_at=?,result='DEV_SEND_SAFETY_BLOCKED'
            WHERE result_at IS NULL AND delivery_id IN (SELECT id FROM notification_deliveries WHERE job_id=?)""".trimIndent(),
            Timestamp.from(blockedAt), jobId)
        val counts = jdbc.query("""SELECT COUNT(*) FILTER (WHERE status='ACCEPTED'),COUNT(*) FILTER (WHERE status='FAILED')
            FROM notification_deliveries WHERE job_id=?""".trimIndent(), { rs, _ -> rs.getInt(1) to rs.getInt(2) }, jobId).single()
        val terminalStatus = if (counts.first > 0) NotificationStatus.PARTIALLY_FAILED else NotificationStatus.FAILED
        jdbc.update("""UPDATE notification_jobs SET status=?,failure_reason='DEV_SEND_SAFETY_BLOCKED',
            accepted_count=?,failed_count=?,finalized_at=? WHERE id=?""".trimIndent(), terminalStatus.name, counts.first, counts.second,
            Timestamp.from(blockedAt), jobId)
        history(jobId, terminalStatus, blockedAt)
        true
    })

    private fun claimDeliveries(now: Instant, limit: Int): List<ClaimedDelivery> = requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
        // Planner upserts lock jobs even on a no-op conflict. Prevent overlap with delivery->job claims.
        // Shared locks remain compatible with other claimers; only calendar reconciliation is excluded.
        jdbc.query("SELECT singleton FROM session_reminder_dispatch_state WHERE singleton=TRUE FOR SHARE", { _, _ -> Unit })
        jdbc.update("""UPDATE notification_deliveries d SET status='FAILED',failed_at=?,last_error_code='DEVICE_UNAVAILABLE',
            next_attempt_at=NULL,lease_owner=NULL,lease_until=NULL
            WHERE EXISTS (SELECT 1 FROM notification_jobs j WHERE j.id=d.job_id AND ${NotificationJobSupport.sql("j")})
              AND d.status IN ('PENDING','RETRY_PENDING','CLAIMED') AND (d.status<>'CLAIMED' OR d.lease_until<=?)
              AND NOT EXISTS (SELECT 1 FROM notification_device_registrations r JOIN notification_recipients recipient
                ON recipient.id=d.recipient_id AND recipient.user_id=r.user_id JOIN auth_sessions s
                ON s.session_id=r.session_id AND s.revoked_at IS NULL AND s.refresh_expires_at>?
                WHERE r.id=d.registration_id)""".trimIndent(), Timestamp.from(clock.instant()), Timestamp.from(now), Timestamp.from(now))
        val owner = UUID.randomUUID()
        val claimedAt = clock.instant()
        val picked = jdbc.query("""SELECT d.id,d.job_id,j.content,r.token_ciphertext,d.attempts,j.first_attempt_at,d.status,
            r.id,r.token_digest,r.registration_version,recipient.user_id,j.session_id,j.reminder_kind,j.valid_until,j.title,j.settlement_id,settlement.afterparty_id,j.settlement_kind,j.settlement_financial_version,j.push_title,j.push_body,j.navigation_target,j.impromptu_id FROM notification_deliveries d
            JOIN notification_jobs j ON j.id=d.job_id
            LEFT JOIN afterparty_settlements settlement ON settlement.id=j.settlement_id
            JOIN notification_recipients recipient ON recipient.id=d.recipient_id
            JOIN notification_device_registrations r ON r.id=d.registration_id AND r.user_id=recipient.user_id
            JOIN auth_sessions s ON s.session_id=r.session_id AND s.revoked_at IS NULL AND s.refresh_expires_at>?
            WHERE ${NotificationJobSupport.sql("j")} AND ((d.status IN ('PENDING','RETRY_PENDING') AND (d.next_attempt_at<=? OR (j.source='SESSION_REMINDER' AND j.valid_until<=?))) OR (d.status='CLAIMED' AND d.lease_until<=?))
            ORDER BY d.next_attempt_at,d.id FOR UPDATE OF d SKIP LOCKED LIMIT ?""".trimIndent(),
            { rs, _ -> ClaimedDelivery(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getBytes(4), owner, rs.getInt(5) + 1,
                rs.getTimestamp(6)?.toInstant() ?: claimedAt, rs.getString(7) == "CLAIMED", rs.getLong(8), rs.getString(9), rs.getLong(10),
                rs.getLong(11), (rs.getObject(12) as? Number)?.toLong(), rs.getString(13)?.let(SessionReminderKind::valueOf), rs.getTimestamp(14)?.toInstant(), rs.getString(15),
                (rs.getObject(16) as? Number)?.toLong(), (rs.getObject(17) as? Number)?.toLong(), rs.getString(18), (rs.getObject(19) as? Number)?.toLong(), rs.getString(20)?.let { NotificationPushPayload(it, rs.getString(21), NotificationNavigationTarget.valueOf(rs.getString(22)), rs.getObject("impromptu_id", Long::class.javaObjectType)) }) },
            Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), limit)
        val eligible = picked.filter { delivery ->
            if (delivery.reminderKind == null || reminders.eligibleUsers(delivery.jobId, claimedAt, delivery.userId).isNotEmpty()) true
            else {
                jdbc.update("UPDATE notification_deliveries SET status='SKIPPED',next_attempt_at=NULL,lease_owner=NULL,lease_until=NULL,last_error_code='REMINDER_UNAVAILABLE' WHERE id=?", delivery.id)
                jdbc.update("UPDATE notification_delivery_attempts SET result_at=?,result='SKIPPED' WHERE delivery_id=? AND result_at IS NULL", Timestamp.from(claimedAt), delivery.id)
                false
            }
        }
        eligible.forEach {
            jdbc.update("""UPDATE notification_deliveries SET status='CLAIMED',attempts=?,lease_owner=?,lease_until=? WHERE id=?""".trimIndent(),
                it.attempts, owner, Timestamp.from(now.plusSeconds(300)), it.id)
            jdbc.update("""INSERT INTO notification_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at)
                VALUES (?,?,?,?)""".trimIndent(), it.id, it.attempts, owner, Timestamp.from(claimedAt))
            jdbc.update("UPDATE notification_jobs SET first_attempt_at=COALESCE(first_attempt_at,?) WHERE id=?", Timestamp.from(claimedAt), it.jobId)
        }
        eligible
    })

    private fun saveResult(delivery: ClaimedDelivery, outcome: PushSendOutcome, now: Instant): Boolean =
        requireNotNull(transactions.execute {
            NotificationMutationGate.worker(jdbc)
            if (!supportedJob(delivery.jobId)) return@execute false
            val retryDelay = maxOf(
                (10L shl (delivery.attempts - 1)).coerceAtMost(600) + ThreadLocalRandom.current().nextLong(6),
                outcome.retryAfterSeconds ?: 0,
            )
            val (status, next) = if (outcome.result == PushResult.RETRYABLE_FAILURE &&
                delivery.validUntil?.let { !now.plusSeconds(retryDelay).isBefore(it) } == true) {
                "SKIPPED" to null
            } else when (outcome.result) {
                PushResult.ACCEPTED -> "ACCEPTED" to null
                PushResult.INVALID_REGISTRATION, PushResult.PERMANENT_FAILURE -> "FAILED" to null
                PushResult.RETRYABLE_FAILURE -> if (delivery.attempts >= 6 || !now.plusSeconds(retryDelay).isBefore(delivery.firstAttemptAt.plusSeconds(3600)))
                    "FAILED" to null else "RETRY_PENDING" to Timestamp.from(now.plusSeconds(retryDelay))
            }
            val updated = jdbc.update("""UPDATE notification_deliveries SET status=?,next_attempt_at=?,lease_owner=NULL,lease_until=NULL,
                accepted_at=?,failed_at=?,last_error_code=? WHERE id=? AND lease_owner=? AND EXISTS (SELECT 1 FROM notification_jobs j WHERE j.id=notification_deliveries.job_id AND ${NotificationJobSupport.sql("j")})""".trimIndent(), status, next,
                if (status == "ACCEPTED") Timestamp.from(now) else null,
                if (status == "FAILED") Timestamp.from(now) else null, outcome.result.name, delivery.id, delivery.owner)
            if (updated != 1) return@execute false
            jdbc.update("""UPDATE notification_delivery_attempts SET result_at=?,result=?,retry_after_seconds=?
                WHERE delivery_id=? AND attempt_number=? AND lease_owner=?""".trimIndent(), Timestamp.from(now), outcome.result.name,
                outcome.retryAfterSeconds, delivery.id, delivery.attempts, delivery.owner)
            if (outcome.result == PushResult.INVALID_REGISTRATION) {
                jdbc.update("""DELETE FROM notification_device_registrations
                    WHERE id=? AND token_digest=? AND registration_version=?""".trimIndent(),
                    delivery.registrationId, delivery.tokenDigest, delivery.registrationVersion)
            }
            status == "FAILED"
        })

    private fun releaseStaleSettlementClaim(delivery: ClaimedDelivery) = transactions.executeWithoutResult {
            NotificationMutationGate.worker(jdbc)
        val at = clock.instant()
        val changed = jdbc.update("UPDATE notification_deliveries SET status='PENDING',next_attempt_at=?,lease_owner=NULL,lease_until=NULL WHERE id=? AND lease_owner=? AND EXISTS (SELECT 1 FROM notification_jobs j WHERE j.id=notification_deliveries.job_id AND ${NotificationJobSupport.sql("j")})",
            Timestamp.from(at),delivery.id,delivery.owner)
        if (changed == 1) jdbc.update("UPDATE notification_delivery_attempts SET result_at=?,result='SKIPPED' WHERE delivery_id=? AND lease_owner=? AND result_at IS NULL",Timestamp.from(at),delivery.id,delivery.owner)
    }

    private fun skipClaim(delivery: ClaimedDelivery) = transactions.executeWithoutResult {
            NotificationMutationGate.worker(jdbc)
        val at = clock.instant()
        val changed = jdbc.update("""UPDATE notification_deliveries SET status='SKIPPED',next_attempt_at=NULL,
            lease_owner=NULL,lease_until=NULL,last_error_code='REMINDER_UNAVAILABLE'
            WHERE id=? AND status='CLAIMED' AND lease_owner=? AND EXISTS (SELECT 1 FROM notification_jobs j WHERE j.id=notification_deliveries.job_id AND ${NotificationJobSupport.sql("j")})""", delivery.id, delivery.owner)
        if (changed == 1) jdbc.update("""UPDATE notification_delivery_attempts SET result_at=?,result='SKIPPED'
            WHERE delivery_id=? AND attempt_number=? AND lease_owner=?""", Timestamp.from(at), delivery.id, delivery.attempts, delivery.owner)
    }

    private data class DeliveryCounts(val total: Int, val accepted: Int, val failed: Int, val skipped: Int)

    private fun finalizeJobs(now: Instant) {
        val ids = jdbc.query("SELECT id FROM notification_jobs WHERE ${NotificationJobSupport.sql()} AND status IN ('SENDING','RETRY_PENDING') ORDER BY id", { rs, _ -> rs.getLong(1) })
        ids.forEach { id ->
            transactions.execute {
            NotificationMutationGate.worker(jdbc)
                val old = jdbc.query("SELECT status FROM notification_jobs WHERE id=? AND ${NotificationJobSupport.sql()} FOR UPDATE", { rs, _ -> rs.getString(1) }, id).singleOrNull() ?: return@execute
                if (old !in setOf("SENDING", "RETRY_PENDING")) return@execute
                val counts = jdbc.query("""SELECT COUNT(*),COUNT(*) FILTER (WHERE status='ACCEPTED'),COUNT(*) FILTER (WHERE status='FAILED'),COUNT(*) FILTER (WHERE status='SKIPPED')
                    FROM notification_deliveries WHERE job_id=?""".trimIndent(), { rs, _ -> DeliveryCounts(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)) }, id).single()
                val status = if (counts.total > counts.accepted + counts.failed + counts.skipped) NotificationStatus.RETRY_PENDING else when {
                    counts.accepted > 0 && counts.failed > 0 -> NotificationStatus.PARTIALLY_FAILED
                    counts.accepted > 0 -> NotificationStatus.COMPLETED
                    counts.failed > 0 -> NotificationStatus.FAILED
                    else -> NotificationStatus.CANCELED
                }
                jdbc.update("UPDATE notification_jobs SET accepted_count=?,failed_count=? WHERE id=?", counts.accepted, counts.failed, id)
                if (old != status.name) {
                    jdbc.update("UPDATE notification_jobs SET status=?,finalized_at=? WHERE id=?", status.name,
                        if (status == NotificationStatus.RETRY_PENDING) null else Timestamp.from(now), id)
                    history(id, status, now)
                }
            }
        }
    }

    private fun supportedJob(jobId: Long): Boolean = jdbc.query(
        "SELECT id FROM notification_jobs WHERE id=? AND ${NotificationJobSupport.sql()}",
        { rs, _ -> rs.getLong(1) }, jobId,
    ).isNotEmpty()

    private fun preflightSession(userId:Long,sessionId:UUID,now:Instant) {
        val count=jdbc.queryForObject("""SELECT count(*) FROM auth_sessions s JOIN users u ON u.id=s.user_id
            WHERE s.user_id=? AND s.session_id=? AND s.revoked_at IS NULL AND s.refresh_expires_at>? AND u.deleted_at IS NULL""",Int::class.java,userId,sessionId,Timestamp.from(now))
        if(count!=1) throw NotificationSessionInvalidException()
    }

    private fun lockValidSession(userId: Long, sessionId: UUID, now: Instant) {
        val active = jdbc.query("""SELECT s.session_id FROM users u JOIN auth_sessions s ON s.user_id=u.id
            WHERE u.id=? AND u.deleted_at IS NULL AND s.session_id=? AND s.revoked_at IS NULL AND s.access_expires_at>?
            FOR UPDATE OF u,s""".trimIndent(), { rs, _ -> rs.getObject(1, UUID::class.java) }, userId, sessionId, Timestamp.from(now)).firstOrNull()
        if (active == null) throw NotificationSessionInvalidException()
    }

    private fun history(id: Long, status: NotificationStatus, now: Instant) {
        jdbc.update("INSERT INTO notification_status_history(job_id,status,changed_at) VALUES (?,?,?)", id, status.name, Timestamp.from(now))
    }

    private fun fingerprint(draft: NotificationDraft): String = MessageDigest.getInstance("SHA-256")
        .digest("${draft.content.value}\u0000${draft.audience.role}\u0000${draft.audience.position}\u0000${draft.scheduledAt}".toByteArray())
        .joinToString("") { "%02x".format(it) }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (error: DataAccessException) {
        throw NotificationStorageException(error)
    } catch (error: SdkException) {
        throw NotificationInfrastructureException(error)
    } catch (error: GeneralSecurityException) {
        throw NotificationInfrastructureException(error)
    } catch (error: IOException) {
        throw NotificationInfrastructureException(error)
    } catch (error: IllegalArgumentException) {
        throw NotificationInfrastructureException(error)
    } catch (error: IllegalStateException) {
        throw NotificationInfrastructureException(error)
    }
}
