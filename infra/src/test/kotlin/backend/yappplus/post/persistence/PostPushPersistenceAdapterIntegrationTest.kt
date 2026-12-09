package backend.yappplus.post.persistence

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.notification.application.NotificationSafetyDecision
import backend.yappplus.notification.application.NotificationSendSafetyPort
import backend.yappplus.notification.application.PushResult
import backend.yappplus.notification.application.PushSendOutcome
import backend.yappplus.notification.crypto.DigestPair
import backend.yappplus.notification.crypto.NotificationTokenProtector
import backend.yappplus.post.application.PostPushMessage
import backend.yappplus.post.application.PostPushSenderPort
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal class PostPushPersistenceAdapterIntegrationTest : BehaviorSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    lateinit var jdbc: JdbcTemplate
    lateinit var adapter: PostPushPersistenceAdapter
    val now = Instant.parse("2026-11-02T12:00:00Z")
    beforeSpec {
        postgres.start()
        Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration").load().migrate()
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        jdbc = JdbcTemplate(source)
        val protector = object : NotificationTokenProtector {
            override fun encrypt(value: String) = value.toByteArray()
            override fun decrypt(value: ByteArray) = String(value)
            override fun digest(value: String) = DigestPair(value.padEnd(64, '0').take(64), null)
        }
        adapter = PostPushPersistenceAdapter(jdbc, protector,
            NotificationSendSafetyPort { NotificationSafetyDecision.ALLOWED }, DataSourceTransactionManager(source),
            java.time.Clock.fixed(now.plusSeconds(2), java.time.ZoneOffset.UTC))
    }
    afterSpec { postgres.stop() }

    fun createPost(seed: String): Triple<Long, Long, Long> {
        val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",
            Long::class.java, "push-$seed")!!
        val year = 2030 + seed.last().digitToInt()
        val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
            VALUES (?,?,?,?) RETURNING id""".trimIndent(),
            Long::class.java, 900 + seed.last().digitToInt(), "푸시 테스트 ${seed}기",
            LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))!!
        val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
            VALUES ('푸시회원',?,'APPLE',?) RETURNING id""".trimIndent(), Long::class.java, "+82109990000${seed.last()}", "push-$seed")!!
        jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,?)",
            user, staff, Timestamp.from(now))
        val post = jdbc.queryForObject("""INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at)
            VALUES (?,?,'SESSION','GROUP','ALL_USERS','공지 제목','본문',?,?,?) RETURNING id""".trimIndent(), Long::class.java,
            generation, staff, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now))!!
        jdbc.update("INSERT INTO post_recipients(post_id,user_id,name_at_publish) VALUES (?,?,'푸시회원')", post, user)
        val job = jdbc.queryForObject("""INSERT INTO post_push_jobs(post_id,title_at_publish,status,created_at,recipient_count)
            VALUES (?,'공지 제목','QUEUED',?,1) RETURNING id""".trimIndent(), Long::class.java, post, Timestamp.from(now))!!
        jdbc.update("INSERT INTO post_push_recipients(job_id,user_id) VALUES (?,?)", job, user)
        return Triple(post, job, user)
    }

    given("발행 시 수신자는 있으나 등록 기기가 없으면") {
        then("일반 알림 기록 없이 기기 없음으로 완료한다") {
            val (post, job, _) = createPost("a1")
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort { PushSendOutcome(PushResult.ACCEPTED) }) { true }
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "NO_DEVICES"
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients", Long::class.java) shouldBe 0
            jdbc.update("UPDATE posts SET title='수정 제목' WHERE id=?", post)
            jdbc.queryForObject("SELECT title_at_publish FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "공지 제목"
        }
    }

    given("유효한 기기가 등록된 공지") {
        then("공지 제목과 postId를 전송하고 기기별 수락을 기록한다") {
            val (post, job, user) = createPost("b2")
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, "a".repeat(64), "b".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "c".repeat(64), "d".repeat(64),
                "fid".toByteArray(), "fcm-token".toByteArray(), "ANDROID", Timestamp.from(now))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "m".repeat(64), "n".repeat(64),
                "fid-2".toByteArray(), "fcm-token-2".toByteArray(), "IOS", Timestamp.from(now))
            jdbc.update("""UPDATE notification_device_registrations SET token_digest=?,token_ciphertext=?,
                registration_version=registration_version+1 WHERE installation_digest=?""".trimIndent(),
                "s".repeat(64), "fresh-token".toByteArray(), "c".repeat(64))
            val sent = mutableListOf<PostPushMessage>()
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort { message ->
                sent += message
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            sent.size shouldBe 2
            sent.map { it.postId }.toSet() shouldBe setOf(post)
            sent.map { it.title }.toSet() shouldBe setOf("공지 제목")
            sent.map { it.payload }.toSet() shouldBe setOf(null)
            sent.map { it.registrationToken }.toSet() shouldBe setOf("fresh-token", "fcm-token-2")
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "COMPLETED"
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs", Long::class.java) shouldBe 0
        }
    }

    given("새 발행 snapshot이 저장된 공지") {
        then("본문 수정 후에도 최초 push heading·body를 전송하고 완료 작업을 재발송하지 않는다") {
            val (post, job, user) = createPost("g7")
            jdbc.update("UPDATE post_push_jobs SET push_heading_at_publish='새 세션 공지가 올라왔어요',push_body_at_publish='발행 제목' WHERE id=?", job)
            jdbc.update("UPDATE posts SET title='수정 제목',content_markdown='수정 본문' WHERE id=?", post)
            val session = UUID.randomUUID()
            jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)", session, user, "7".repeat(64), "8".repeat(64), Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,installation_ciphertext,token_ciphertext,platform,updated_at) VALUES (?,?,?,?,?,?,?,?)", user, session, "7".repeat(64), "8".repeat(64), "fid".toByteArray(), "token".toByteArray(), "IOS", Timestamp.from(now))
            val sent = mutableListOf<PostPushMessage>()
            val sender = PostPushSenderPort { sent += it; PushSendOutcome(PushResult.ACCEPTED) }
            adapter.dispatchDue(now.plusSeconds(1), 100, sender) { true }
            adapter.dispatchDue(now.plusSeconds(2), 100, sender) { true }
            sent.size shouldBe 1
            sent.single().title shouldBe "공지 제목"
            sent.single().payload?.title shouldBe "새 세션 공지가 올라왔어요"
            sent.single().payload?.body shouldBe "발행 제목"
            sent.single().payload?.navigationTarget?.name shouldBe "POST_DETAIL"
        }
    }

    given("공지 삭제가 대기 작업보다 먼저 확정되면") {
        then("전송을 시작하지 않고 이미 기록한 수신자만 보존한다") {
            val (post, job, _) = createPost("c3")
            val identity = jdbc.query("SELECT generation_id,author_staff_id FROM posts WHERE id=?",
                { rs, _ -> rs.getLong(1) to rs.getLong(2) }, post).single()
            AdminPostPersistenceAdapter(jdbc).deletePost(identity.first, post, identity.second, now.plusSeconds(1))
            var sent = 0
            adapter.dispatchDue(now.plusSeconds(2), 100, PostPushSenderPort {
                sent++
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            sent shouldBe 0
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "CANCELED"
            jdbc.queryForObject("SELECT COUNT(*) FROM post_push_recipients WHERE job_id=?", Long::class.java, job) shouldBe 1
        }
    }

    given("FCM 일시 실패로 재시도 중인 공지를 삭제하면") {
        then("이미 시도한 결과를 보존하고 남은 재시도를 중단한다") {
            val (post, job, user) = createPost("d4")
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, "e".repeat(64), "f".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "g".repeat(64), "h".repeat(64),
                "fid-retry".toByteArray(), "fcm-retry".toByteArray(), "ANDROID", Timestamp.from(now))
            var calls = 0
            val sender = PostPushSenderPort {
                calls++
                PushSendOutcome(PushResult.RETRYABLE_FAILURE, retryAfterSeconds = 90)
            }
            adapter.dispatchDue(now.plusSeconds(1), 100, sender) { true }
            jdbc.queryForObject("SELECT status FROM post_push_deliveries WHERE job_id=?", String::class.java, job) shouldBe "RETRY_PENDING"
            val nextAttempt = jdbc.queryForObject("SELECT next_attempt_at FROM post_push_deliveries WHERE job_id=?", Timestamp::class.java, job)!!.toInstant()
            (nextAttempt.isBefore(now.plusSeconds(92))) shouldBe false
            val identity = jdbc.query("SELECT generation_id,author_staff_id FROM posts WHERE id=?",
                { rs, _ -> rs.getLong(1) to rs.getLong(2) }, post).single()
            AdminPostPersistenceAdapter(jdbc).deletePost(identity.first, post, identity.second, now.plusSeconds(2))
            adapter.dispatchDue(now.plusSeconds(600), 100, sender) { true }
            calls shouldBe 1
            jdbc.queryForObject("SELECT status FROM post_push_deliveries WHERE job_id=?", String::class.java, job) shouldBe "CANCELED"
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "CANCELED"
        }
    }
    given("FCM 요청이 시작된 뒤 공지가 삭제되면") {
        then("외부 수락은 기록하고 새 재시도는 만들지 않는다") {
            val (post, job, user) = createPost("e5")
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, "i".repeat(64), "j".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "k".repeat(64), "l".repeat(64),
                "fid-inflight".toByteArray(), "fcm-inflight".toByteArray(), "ANDROID", Timestamp.from(now))
            val identity = jdbc.query("SELECT generation_id,author_staff_id FROM posts WHERE id=?",
                { rs, _ -> rs.getLong(1) to rs.getLong(2) }, post).single()
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort {
                AdminPostPersistenceAdapter(jdbc).deletePost(identity.first, post, identity.second, now.plusSeconds(2))
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "CANCELED"
            jdbc.queryForObject("SELECT accepted_count FROM post_push_jobs WHERE id=?", Int::class.java, job) shouldBe 1
            jdbc.queryForObject("SELECT status FROM post_push_deliveries WHERE job_id=?", String::class.java, job) shouldBe "ACCEPTED"
        }
    }
    given("기기 등록 소유자와 세션 소유자가 다르면") {
        then("해당 기기를 공지 수신자의 발송 대상으로 사용하지 않는다") {
            val (_, job, user) = createPost("f6")
            val other = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('다른 회원','+821099000009','APPLE','push-other-f6') RETURNING id""".trimIndent(), Long::class.java)!!
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, other, "o".repeat(64), "p".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "q".repeat(64), "r".repeat(64),
                "fid-mismatch".toByteArray(), "fcm-mismatch".toByteArray(), "ANDROID", Timestamp.from(now))
            var sent = 0
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort {
                sent++
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            sent shouldBe 0
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "NO_DEVICES"
        }
    }
    given("전송 중단으로 기기 claim의 lease가 만료되면") {
        then("같은 기기를 한 작업으로 다시 점유하고 새 시도 번호를 기록한다") {
            val (_, job, user) = createPost("h8")
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, "t".repeat(64), "u".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "v".repeat(64), "w".repeat(64),
                "fid-lease".toByteArray(), "fcm-lease".toByteArray(), "ANDROID", Timestamp.from(now))
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort { error("호출하면 안 됨") }) { false }
            val delivery = jdbc.queryForObject("SELECT id FROM post_push_deliveries WHERE job_id=?", Long::class.java, job)!!
            val oldOwner = UUID.randomUUID()
            jdbc.update("""UPDATE post_push_deliveries SET status='CLAIMED',attempts=1,lease_owner=?,lease_until=? WHERE id=?""".trimIndent(),
                oldOwner, Timestamp.from(now.minusSeconds(1)), delivery)
            jdbc.update("INSERT INTO post_push_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at) VALUES (?,1,?,?)",
                delivery, oldOwner, Timestamp.from(now.minusSeconds(60)))
            var calls = 0
            adapter.dispatchDue(now.plusSeconds(2), 100, PostPushSenderPort {
                calls++
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            calls shouldBe 1
            jdbc.queryForObject("SELECT attempts FROM post_push_deliveries WHERE id=?", Int::class.java, delivery) shouldBe 2
            jdbc.queryForObject("SELECT COUNT(*) FROM post_push_delivery_attempts WHERE delivery_id=?", Long::class.java, delivery) shouldBe 2
        }
        then("여섯 번째 시도의 lease까지 만료되면 다시 전송하지 않고 최종 실패로 종료한다") {
            val (_, job, user) = createPost("h9")
            val session = UUID.randomUUID()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, "x".repeat(64), "y".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(7200)))
            jdbc.update("""INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,
                installation_ciphertext,token_ciphertext,platform,updated_at)
                VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user, session, "z".repeat(64), "a".repeat(64),
                "fid-cap".toByteArray(), "fcm-cap".toByteArray(), "ANDROID", Timestamp.from(now))
            adapter.dispatchDue(now.plusSeconds(1), 100, PostPushSenderPort { error("호출하면 안 됨") }) { false }
            val delivery = jdbc.queryForObject("SELECT id FROM post_push_deliveries WHERE job_id=?", Long::class.java, job)!!
            val oldOwner = UUID.randomUUID()
            jdbc.update("""UPDATE post_push_deliveries SET status='CLAIMED',attempts=6,lease_owner=?,lease_until=? WHERE id=?""".trimIndent(),
                oldOwner, Timestamp.from(now.minusSeconds(1)), delivery)
            jdbc.update("INSERT INTO post_push_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at) VALUES (?,6,?,?)",
                delivery, oldOwner, Timestamp.from(now.minusSeconds(60)))
            var calls = 0
            adapter.dispatchDue(now.plusSeconds(2), 100, PostPushSenderPort {
                calls++
                PushSendOutcome(PushResult.ACCEPTED)
            }) { true }
            calls shouldBe 0
            jdbc.queryForObject("SELECT attempts FROM post_push_deliveries WHERE id=?", Int::class.java, delivery) shouldBe 6
            jdbc.queryForObject("SELECT status FROM post_push_deliveries WHERE id=?", String::class.java, delivery) shouldBe "FAILED"
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE id=?", String::class.java, job) shouldBe "FAILED"
        }
    }
})
