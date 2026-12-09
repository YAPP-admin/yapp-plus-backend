package backend.yappplus.notification.persistence

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.notification.*
import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.DigestPair
import backend.yappplus.notification.crypto.NotificationTokenProtector
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import software.amazon.awssdk.core.exception.SdkClientException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.sql.Timestamp

internal class NotificationPersistenceAdapterIntegrationTest : BehaviorSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    lateinit var jdbc: JdbcTemplate
    lateinit var adapter: NotificationPersistenceAdapter
    val now = Instant.now()
    val protector = object : NotificationTokenProtector {
        var activeKey = "key-1"
        var previousKey: String? = null
        override fun encrypt(value: String) = value.toByteArray()
        override fun decrypt(value: ByteArray) = String(value)
        override fun digest(value: String) = DigestPair(MessageDigest.getInstance("SHA-256")
            .digest("$activeKey:$value".toByteArray()).joinToString("") { "%02x".format(it) }, previousKey?.let { key ->
            MessageDigest.getInstance("SHA-256").digest("$key:$value".toByteArray()).joinToString("") { "%02x".format(it) }
        })
    }
    beforeSpec {
        postgres.start()
        Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration").load().migrate()
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        jdbc = JdbcTemplate(source)
        adapter = NotificationPersistenceAdapter(jdbc, protector,
            NotificationSendSafetyPort { NotificationSafetyDecision.ALLOWED }, DataSourceTransactionManager(source))
    }
    afterSpec { postgres.stop() }

    given("승인된 회원과 예약된 알림") {
        then("취소한 알림은 수신자를 만들지 않고 같은 키의 다른 요청은 거부한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-1','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            val draft = NotificationDraft(NotificationContent("공지"), NotificationAudience(NotificationTargetRole.ALL_USERS), now.plusSeconds(60), now)
            try {
                val created = adapter.create(staff, "same-key", draft)
                adapter.create(staff, "same-key", draft).id shouldBe created.id
                shouldThrow<NotificationIdempotencyConflictException> {
                    adapter.create(staff, "same-key", draft.copy(content = NotificationContent("다른 공지")))
                }
                adapter.cancel(created.id, now) shouldBe CancelResult.CANCELED
                adapter.cancel(created.id, now) shouldBe CancelResult.ALREADY_CANCELED
                adapter.dispatchDue(now.plusSeconds(120), 100, PushSenderPort { PushResult.ACCEPTED })
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE job_id=?", Int::class.java, created.id) shouldBe 0
            } finally {
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }

    given("수신자가 없는 즉시 알림") {
        then("대상자 없음 상태와 상태 이력을 남긴다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-2','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            try {
                val job = adapter.create(staff, "empty-key", NotificationDraft(NotificationContent("공지"), NotificationAudience(NotificationTargetRole.PLAYER), null, now))
                adapter.dispatchDue(now.plusSeconds(1), 100, PushSenderPort { PushResult.ACCEPTED })
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, job.id) shouldBe "NO_RECIPIENTS"
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_status_history WHERE job_id=?", Int::class.java, job.id) shouldBe 3
            } finally {
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }

    given("현재 기수에 승인된 PLAYER 회원이 있지만 등록 기기가 없으면") {
        then("사용자 수신 기록을 남기고 기기 없음으로 확정한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-3','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            val today = LocalDate.ofInstant(now, ZoneId.of("Asia/Seoul"))
            val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                VALUES (86001,'알림 기수',?,?) RETURNING id""".trimIndent(), Long::class.java,
                java.sql.Date.valueOf(today.minusDays(1)), java.sql.Date.valueOf(today.plusDays(1)))!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('알림회원','+821099998601','APPLE','notify-user') RETURNING id""".trimIndent(), Long::class.java)!!
            val member = jdbc.queryForObject("""INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at)
                VALUES (?,'APPROVED','STAFF','PLAYER',?,CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java, user, staff)!!
            val membership = jdbc.queryForObject("""INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at)
                VALUES (?,?,?,'PLAYER','PLAYER','PM',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java,
                user, member, generation)!!
            try {
                val job = adapter.create(staff, "player-no-device", NotificationDraft(NotificationContent("공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                adapter.dispatchDue(now.plusSeconds(1), 100, PushSenderPort { PushResult.ACCEPTED })
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, job.id) shouldBe "NO_DEVICES"
                jdbc.queryForObject("SELECT recipient_count FROM notification_jobs WHERE id=?", Int::class.java, job.id) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE job_id=? AND user_id=?", Int::class.java, job.id, user) shouldBe 1

                val sessionId = UUID.randomUUID()
                jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                    VALUES (?,?,?,?,?,?)""".trimIndent(), sessionId, user, "c".repeat(64), "d".repeat(64),
                    Timestamp.from(Instant.now().plusSeconds(3600)), Timestamp.from(Instant.now().plusSeconds(86400)))
                adapter.registerDevice(DeviceRegistrationCommand(user, sessionId, "fid_8601", DevicePlatform.ANDROID, "fcm-token-8601"), now)
                shouldThrow<NotificationDeviceConflictException> {
                    adapter.registerDevice(DeviceRegistrationCommand(user, sessionId, "fid_8601", DevicePlatform.IOS, "different-token"), now)
                }
                val second = adapter.create(staff, "player-device", NotificationDraft(NotificationContent("두 번째 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                var deliveredToken: String? = null
                val beforeSend = Instant.now()
                adapter.dispatchDue(now.plusSeconds(2), 100, PushSenderPort { message ->
                    message.payload shouldBe NotificationPushPolicy.general("두 번째 공지")
                    deliveredToken = message.registrationToken
                    PushResult.ACCEPTED
                })
                deliveredToken shouldBe "fcm-token-8601"
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, second.id) shouldBe "COMPLETED"
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_attempts a JOIN notification_deliveries d ON d.id=a.delivery_id WHERE d.job_id=?", Int::class.java, second.id) shouldBe 1

                val oversized = adapter.create(staff, "oversized-push", NotificationDraft(NotificationContent("목록은 그대로"), NotificationAudience(NotificationTargetRole.ALL_USERS), null, now))
                jdbc.update("UPDATE notification_jobs SET push_body=? WHERE id=?", "😀".repeat(1000), oversized.id)
                val following = adapter.create(staff, "following-push", NotificationDraft(NotificationContent("다음 알림"), NotificationAudience(NotificationTargetRole.ALL_USERS), null, now))
                adapter.dispatchDue(now.plusSeconds(2), 100, PushSenderPort { message ->
                    try { backend.yappplus.notification.fcm.buildNotificationMessage(message); PushResult.ACCEPTED }
                    catch (_: IllegalArgumentException) { PushResult.PERMANENT_FAILURE }
                })
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, oversized.id) shouldBe "FAILED"
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, following.id) shouldBe "COMPLETED"
                UserNotificationListAdapter(jdbc).find(user, null, 20).first { it.content == "목록은 그대로" }.navigationTarget shouldBe NotificationNavigationTarget.NOTIFICATION_LIST

                val resultAt = jdbc.queryForObject("""SELECT a.result_at FROM notification_delivery_attempts a
                    JOIN notification_deliveries d ON d.id=a.delivery_id WHERE d.job_id=?""".trimIndent(), Timestamp::class.java, second.id)!!.toInstant()
                (resultAt >= beforeSend) shouldBe true
                val finalizedAt = jdbc.queryForObject("SELECT finalized_at FROM notification_jobs WHERE id=?", Timestamp::class.java, second.id)!!.toInstant()
                (finalizedAt >= resultAt) shouldBe true

                protector.previousKey = protector.activeKey
                protector.activeKey = "key-2"
                val rotated = adapter.create(staff, "player-rotated-token", NotificationDraft(NotificationContent("세 번째 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                adapter.dispatchDue(now.plusSeconds(3), 100, PushSenderPort { message ->
                    message.registrationToken shouldBe "fcm-token-8601"
                    adapter.registerDevice(DeviceRegistrationCommand(user, sessionId, "fid_8601", DevicePlatform.ANDROID, "fcm-token-8602"), now.plusSeconds(3))
                    PushResult.INVALID_REGISTRATION
                })
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, rotated.id) shouldBe "FAILED"
                jdbc.queryForObject("SELECT registration_version FROM notification_device_registrations WHERE user_id=?", Long::class.java, user) shouldBe 2L
                val latest = jdbc.queryForObject("SELECT token_ciphertext FROM notification_device_registrations WHERE user_id=?", ByteArray::class.java, user)!!
                String(latest) shouldBe "fcm-token-8602"

                val staleLease = adapter.create(staff, "player-stale-lease", NotificationDraft(NotificationContent("네 번째 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                adapter.dispatchDue(now.plusSeconds(4), 100, PushSenderPort { message ->
                    message.registrationToken shouldBe "fcm-token-8602"
                    jdbc.update("UPDATE notification_deliveries SET lease_owner=? WHERE job_id=?", UUID.randomUUID(), staleLease.id)
                    PushResult.INVALID_REGISTRATION
                })
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_device_registrations WHERE user_id=?", Int::class.java, user) shouldBe 1

                val blockedAdapter = NotificationPersistenceAdapter(jdbc, protector,
                    NotificationSendSafetyPort { NotificationSafetyDecision.BLOCKED }, DataSourceTransactionManager(jdbc.dataSource!!))
                val blocked = blockedAdapter.create(staff, "player-blocked", NotificationDraft(NotificationContent("다섯 번째 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                blockedAdapter.dispatchDue(now.plusSeconds(5), 100, PushSenderPort { error("안전 차단 후 전송하면 안 된다") }).safetyBlocked shouldBe 1
                jdbc.queryForObject("SELECT failure_reason FROM notification_jobs WHERE id=?", String::class.java, blocked.id) shouldBe "DEV_SEND_SAFETY_BLOCKED"

                var safetyChecks = 0
                val shrinkingSafety = NotificationSendSafetyPort {
                    safetyChecks++
                    if (safetyChecks == 1) NotificationSafetyDecision.ALLOWED else NotificationSafetyDecision.BLOCKED
                }
                val preSendAdapter = NotificationPersistenceAdapter(jdbc, protector, shrinkingSafety, DataSourceTransactionManager(jdbc.dataSource!!))
                val preSendJob = preSendAdapter.create(staff, "allowlist-before-send", NotificationDraft(NotificationContent("직전 차단 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                var preSendCalls = 0
                preSendAdapter.dispatchDue(now.plusSeconds(6), 100, PushSenderPort {
                    preSendCalls++
                    PushResult.ACCEPTED
                }).safetyBlocked shouldBe 1
                safetyChecks shouldBe 2
                preSendCalls shouldBe 0
                jdbc.queryForObject("SELECT failure_reason FROM notification_jobs WHERE id=?", String::class.java, preSendJob.id) shouldBe "DEV_SEND_SAFETY_BLOCKED"

                var currentSafety = NotificationSafetyDecision.ALLOWED
                val changingSafety = NotificationSendSafetyPort { currentSafety }
                val retryAdapter = NotificationPersistenceAdapter(jdbc, protector, changingSafety, DataSourceTransactionManager(jdbc.dataSource!!))
                val retryJob = retryAdapter.create(staff, "allowlist-restart", NotificationDraft(NotificationContent("재시도 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                var retrySends = 0
                retryAdapter.dispatchDue(now.plusSeconds(7), 100, PushSenderPort {
                    retrySends++
                    PushResult.RETRYABLE_FAILURE
                })
                retrySends shouldBe 1
                currentSafety = NotificationSafetyDecision.BLOCKED
                val restartedWorker = NotificationPersistenceAdapter(jdbc, protector, changingSafety, DataSourceTransactionManager(jdbc.dataSource!!))
                (restartedWorker.dispatchDue(now.plusSeconds(600), 100, PushSenderPort {
                    retrySends++
                    PushResult.ACCEPTED
                }).safetyBlocked > 0) shouldBe true
                retrySends shouldBe 1
                jdbc.queryForObject("SELECT failure_reason FROM notification_jobs WHERE id=?", String::class.java, retryJob.id) shouldBe "DEV_SEND_SAFETY_BLOCKED"

                val oldRegistrationId = jdbc.queryForObject("SELECT id FROM notification_device_registrations WHERE user_id=?", Long::class.java, user)!!
                val crossUserJob = adapter.create(staff, "cross-user-pending", NotificationDraft(NotificationContent("소유권 공지"),
                    NotificationAudience(NotificationTargetRole.PLAYER, backend.yappplus.user.Position.PM), null, now))
                var crossUserSends = 0
                adapter.dispatchDue(now.plusSeconds(700), 100, PushSenderPort {
                    crossUserSends++
                    PushResult.RETRYABLE_FAILURE
                })
                crossUserSends shouldBe 1
                val otherUser = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                    VALUES ('기기이전회원','+821099998602','APPLE','notify-other-user') RETURNING id""".trimIndent(), Long::class.java)!!
                val otherSession = UUID.randomUUID()
                jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                    VALUES (?,?,?,?,?,?)""".trimIndent(), otherSession, otherUser, "1".repeat(64), "2".repeat(64),
                    Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(86400)))
                try {
                    adapter.registerDevice(DeviceRegistrationCommand(otherUser, otherSession, "fid_8601", DevicePlatform.ANDROID, "other-user-token"), now.plusSeconds(701))
                    val newRegistrationId = jdbc.queryForObject("SELECT id FROM notification_device_registrations WHERE user_id=?", Long::class.java, otherUser)!!
                    (newRegistrationId != oldRegistrationId) shouldBe true
                    adapter.dispatchDue(now.plusSeconds(1200), 100, PushSenderPort {
                        crossUserSends++
                        PushResult.ACCEPTED
                    })
                    crossUserSends shouldBe 1
                    jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, crossUserJob.id) shouldBe "FAILED"
                    jdbc.queryForObject("SELECT last_error_code FROM notification_deliveries WHERE job_id=?", String::class.java, crossUserJob.id) shouldBe "DEVICE_UNAVAILABLE"
                } finally {
                    jdbc.update("DELETE FROM notification_device_registrations WHERE user_id=?", otherUser)
                    jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", otherUser)
                    jdbc.update("DELETE FROM users WHERE id=?", otherUser)
                }

                val unavailableProtector = object : NotificationTokenProtector {
                    override fun encrypt(value: String): ByteArray = error("unused")
                    override fun decrypt(value: ByteArray): String = error("unused")
                    override fun digest(value: String): DigestPair = throw SdkClientException.builder().message("fake KMS failure").build()
                }
                val unavailableAdapter = NotificationPersistenceAdapter(jdbc, unavailableProtector,
                    NotificationSendSafetyPort { NotificationSafetyDecision.ALLOWED }, DataSourceTransactionManager(jdbc.dataSource!!))
                shouldThrow<NotificationInfrastructureException> {
                    unavailableAdapter.registerDevice(DeviceRegistrationCommand(user, sessionId, "fid_failure", DevicePlatform.ANDROID, "token-failure"), now.plusSeconds(6))
                }
            } finally {
                protector.activeKey = "key-1"
                protector.previousKey = null
                jdbc.update("DELETE FROM notification_delivery_attempts WHERE delivery_id IN (SELECT id FROM notification_deliveries WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?))", staff)
                jdbc.update("DELETE FROM notification_deliveries WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM notification_device_registrations WHERE user_id=?", user)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
                jdbc.update("DELETE FROM memberships WHERE id=?", membership)
                jdbc.update("DELETE FROM members WHERE id=?", member)
                jdbc.update("DELETE FROM users WHERE id=?", user)
                jdbc.update("DELETE FROM generations WHERE id=?", generation)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
