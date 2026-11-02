package backend.yappplus.notification.persistence

import backend.yappplus.notification.application.UserNotificationAnchor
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
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-list-staff',crypt('secret',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('목록회원','+821099998901','APPLE','notify-list-user') RETURNING id""".trimIndent(), Long::class.java)!!
            val other = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('다른회원','+821099998902','APPLE','notify-list-other') RETURNING id""".trimIndent(), Long::class.java)!!
            val at = Instant.parse("2026-11-01T15:00:00Z")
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

                val first = adapter.find(user, null, 21)
                first.map { it.id } shouldBe ids.reversed()
                first.map { it.content }.toSet().size shouldBe 21
                val second = adapter.find(user, UserNotificationAnchor(first[19].createdAt, first[19].id), 21)
                second.map { it.id } shouldBe listOf(ids.first())
                adapter.find(other, null, 21).single().content shouldBe "타인 내용"
            } finally {
                jdbc.update("DELETE FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM users WHERE id IN (?,?)", user, other)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
