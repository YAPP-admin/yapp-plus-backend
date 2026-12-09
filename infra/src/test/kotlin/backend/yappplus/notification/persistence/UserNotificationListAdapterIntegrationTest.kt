package backend.yappplus.notification.persistence

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.notification.application.UserNotificationAnchor
import backend.yappplus.notification.application.POST_NOTIFICATION_CONTENT
import backend.yappplus.notification.application.UserNotificationType
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant

internal class UserNotificationListAdapterIntegrationTest : BehaviorSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    lateinit var jdbc: JdbcTemplate
    lateinit var adapter: UserNotificationListAdapter
    beforeSpec {
        postgres.start()
        Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration").load().migrate()
        jdbc = JdbcTemplate(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        adapter = UserNotificationListAdapter(jdbc)
    }
    afterSpec { postgres.stop() }

    given("기기 등록과 전송 상태가 서로 다른 사용자별 수신 기록") {
        then("본인 기록만 생성 시각·ID 역순으로 페이지를 나누고 발송 결과로 거르지 않는다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-list-staff','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('목록회원','+821099998901','APPLE','notify-list-user') RETURNING id""".trimIndent(), Long::class.java)!!
            val other = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('다른회원','+821099998902','APPLE','notify-list-other') RETURNING id""".trimIndent(), Long::class.java)!!
            val at = Instant.parse("2026-11-01T15:00:00Z")
            var createdPost: Long? = null
            var createdGeneration: Long? = null
            try {
                val ids = (1..21).map { index ->
                    val status = when (index % 3) { 0 -> "NO_DEVICES"; 1 -> "FAILED"; else -> "RETRY_PENDING" }
                    val job = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                        VALUES (?,?,?,?,'ALL_USERS',?,?) RETURNING id""".trimIndent(), Long::class.java,
                        staff, "list-$index", "a".repeat(64), "내용 $index", status, Timestamp.from(at))!!
                    jdbc.queryForObject("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) RETURNING id",
                        Long::class.java, job, user, Timestamp.from(at))!!
                }
                val otherJob = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                    VALUES (?,?,?,'타인 내용','ALL_USERS','COMPLETED',?) RETURNING id""".trimIndent(), Long::class.java,
                    staff, "list-other", "b".repeat(64), Timestamp.from(at))!!
                jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?)", otherJob, other, Timestamp.from(at))
                val scheduled = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                    VALUES (?,?,?,'예약 대기','ALL_USERS','SCHEDULED',?) RETURNING id""".trimIndent(), Long::class.java,
                    staff, "list-scheduled", "c".repeat(64), Timestamp.from(at))!!
                jdbc.update("UPDATE notification_jobs SET status='CANCELED' WHERE id=?", scheduled)
                val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                    VALUES (99123,'알림 목록 기수','2026-01-01','2026-12-31') RETURNING id""".trimIndent(), Long::class.java)!!
                createdGeneration = generation
                val post = jdbc.queryForObject("""INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at)
                    VALUES (?,?,'SESSION','GROUP','ALL_USERS','목록 공지','본문',?,?,?) RETURNING id""".trimIndent(), Long::class.java,
                    generation, staff, Timestamp.from(at), Timestamp.from(at), Timestamp.from(at))!!
                createdPost = post
                val postRecipient = jdbc.queryForObject("""INSERT INTO notification_recipients(post_id,user_id,created_at,content_at_create)
                    VALUES (?,?,?,?) RETURNING id""".trimIndent(), Long::class.java, post, user, Timestamp.from(at), POST_NOTIFICATION_CONTENT)!!

                val first = adapter.find(user, null, 21)
                first.map { it.id } shouldBe listOf(postRecipient) + ids.reversed().take(20)
                first.first().type shouldBe UserNotificationType.POST
                first.first().postId shouldBe post
                first.first().content shouldBe POST_NOTIFICATION_CONTENT
                first.drop(1).map { it.type }.toSet() shouldBe setOf(UserNotificationType.GENERAL)
                first.drop(1).map { it.postId }.toSet() shouldBe setOf(null)
                val second = adapter.find(user, UserNotificationAnchor(first[19].createdAt, first[19].id), 21)
                second.map { it.id } shouldBe ids.take(2).reversed()
                jdbc.update("UPDATE posts SET deleted_at=?,deleted_by_staff_id=? WHERE id=?", Timestamp.from(at.plusSeconds(1)), staff, post)
                adapter.find(user, null, 1).single().postId shouldBe post
                adapter.find(other, null, 21).single().content shouldBe "타인 내용"
            } finally {
                createdPost?.let { jdbc.update("DELETE FROM notification_recipients WHERE post_id=?", it) }
                createdPost?.let { jdbc.update("DELETE FROM posts WHERE id=?", it) }
                createdGeneration?.let { jdbc.update("DELETE FROM generations WHERE id=?", it) }
                jdbc.update("DELETE FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM users WHERE id IN (?,?)", user, other)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
