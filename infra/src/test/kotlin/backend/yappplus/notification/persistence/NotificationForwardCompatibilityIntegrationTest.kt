package backend.yappplus.notification.persistence

import backend.yappplus.notification.*
import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.DigestPair
import backend.yappplus.notification.crypto.NotificationTokenProtector
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class NotificationForwardCompatibilityIntegrationTest : BehaviorSpec({
    given("새 버전 source·kind·이동 목적지가 함께 존재하는 격리 DB") {
        then("구 worker는 미지원 작업의 모든 행을 보존하고 선두 미래 작업 뒤의 기존 알림만 전송한다") {
            PostgreSQLContainer("postgres:17-alpine").use { pg ->
                pg.start()
                Flyway.configure().dataSource(pg.jdbcUrl, pg.username, pg.password).locations("classpath:db/migration").load().migrate()
                val source = DriverManagerDataSource(pg.jdbcUrl, pg.username, pg.password)
                val jdbc = JdbcTemplate(source)
                val now = Instant.parse("2026-11-20T08:59:00Z")
                val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('future-worker',crypt('test-only',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
                val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('미래 호환 검증','+821099981820','GOOGLE','future-worker') RETURNING id", Long::class.java)!!
                jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now())", user)
                val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (1829,'미래 호환','2026-01-01','2026-12-31') RETURNING id", Long::class.java)!!
                jdbc.update("INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER','SERVER',now(),now())", user, generation)
                val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'미래 알림','REGULAR','2026-11-21T05:00:00Z','2026-11-21T09:00:00Z','장소') RETURNING id", Long::class.java, generation)!!
                val auth = UUID.randomUUID()
                jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)", auth, user, "a".repeat(64), "b".repeat(64), Timestamp.from(now.plusSeconds(86400)), Timestamp.from(now.plusSeconds(604800)))
                val crypto = object : NotificationTokenProtector {
                    override fun encrypt(value: String) = value.toByteArray()
                    override fun decrypt(value: ByteArray) = String(value)
                    override fun digest(value: String) = DigestPair(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }, null)
                }
                val adapter = NotificationPersistenceAdapter(jdbc, crypto, NotificationSendSafetyPort { NotificationSafetyDecision.ALLOWED }, DataSourceTransactionManager(source), Clock.fixed(now, ZoneOffset.UTC))
                adapter.registerDevice(DeviceRegistrationCommand(user, auth, "future-fid", DevicePlatform.IOS, "test-registration"), now)
                // Fixture-only relaxation simulates a later schema. Production constraints stay unchanged.
                listOf("ck_notification_jobs_source", "ck_notification_jobs_role", "ck_notification_jobs_push_snapshot").forEach { jdbc.execute("ALTER TABLE notification_jobs DROP CONSTRAINT $it") }
                fun future(kind: Int): Long {
                    val eventSource = when(kind) { 1 -> "FUTURE_EVENT"; 2, 8, 9 -> "SESSION_REMINDER"; 3 -> "SETTLEMENT"; else -> "GENERAL" }
                    val status = when(kind) { 2 -> "SCHEDULED"; 3 -> "SENDING"; 4 -> "RETRY_PENDING"; else -> "QUEUED" }
                    return jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,target_position,status,created_at,source,session_id,reminder_kind,settlement_kind,scheduled_at,push_title,push_body,navigation_target)
                        VALUES (?,?,?,'미래 원문',?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""", Long::class.java,
                        staff, "future-$kind", "f".repeat(64), if(kind == 5) "FUTURE_ROLE" else if(kind == 8) "PLAYER" else if(kind == 9) "OB_AND_PLAYER" else "ALL_USERS", if(kind == 6) "FUTURE_POS" else null, status, Timestamp.from(now.minusSeconds(3600)), eventSource,
                        if(kind in listOf(2,8,9)) session else null, if(kind == 8) "DAY_BEFORE_REGULAR" else if(kind == 9) "BEFORE_ATTENDANCE_END" else if(kind == 2 || kind == 7) "FUTURE_REMINDER" else null, if(kind == 3) "FUTURE_KIND" else null,
                        Timestamp.from(now.minusSeconds(3600)), if(kind == 4 || kind == 8) "미래 제목" else null, if(kind == 4 || kind == 8) "미래 본문" else null, if(kind == 4 || kind == 8) "FUTURE_TARGET" else null)!!
                }
                val ids = (1..9).map(::future)
                ids.forEachIndexed { index, job ->
                    val recipient = jdbc.queryForObject("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) RETURNING id", Long::class.java, job, user, Timestamp.from(now))!!
                    val delivery = jdbc.queryForObject("INSERT INTO notification_deliveries(job_id,recipient_id,registration_id,status,next_attempt_at,created_at,lease_owner,lease_until,attempts) VALUES (?,?,NULL,?,?,?, ?,?,?) RETURNING id", Long::class.java,
                        job, recipient, if(index == 2) "CLAIMED" else "PENDING", Timestamp.from(now.minusSeconds(60)), Timestamp.from(now), if(index == 2) UUID.randomUUID() else null, if(index == 2) Timestamp.from(now.minusSeconds(1)) else null, if(index == 2) 1 else 0)!!
                    if(index == 2) jdbc.update("INSERT INTO notification_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at) SELECT id,1,lease_owner,? FROM notification_deliveries WHERE id=?", Timestamp.from(now.minusSeconds(600)), delivery)
                }
                fun snapshot(): List<String?> = listOf("notification_jobs", "notification_recipients", "notification_deliveries", "notification_delivery_attempts").flatMap { table ->
                    val predicate = when(table) {
                        "notification_jobs" -> "id IN (${ids.joinToString(",")})"
                        "notification_delivery_attempts" -> "delivery_id IN (SELECT id FROM notification_deliveries WHERE job_id IN (${ids.joinToString(",")}))"
                        else -> "job_id IN (${ids.joinToString(",")})"
                    }
                    jdbc.queryForList("SELECT to_jsonb(t)::text FROM $table t WHERE $predicate ORDER BY id", String::class.java)
                }
                val before = snapshot()
                val known = adapter.create(staff, "known-after-future", NotificationDraft(NotificationContent("기존 알림"), NotificationAudience(NotificationTargetRole.ALL_USERS), null, now))
                val sent = mutableListOf<PushMessage>()
                repeat(2) { adapter.dispatchDue(now, 100, PushSenderPort { sent += it; PushResult.ACCEPTED }) }
                snapshot() shouldBe before
                sent.map { it.notificationId } shouldBe listOf(known.id)
                UserNotificationListAdapter(jdbc).find(user, null, 20).map { it.content } shouldBe listOf("기존 알림")
            }
        }
    }
})
