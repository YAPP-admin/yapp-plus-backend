package backend.yappplus.notification.persistence

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer

internal class NotificationSnapshotMigrationIntegrationTest : BehaviorSpec({
    given("V48의 기존 알림 작업을 가진 PostgreSQL") {
        then("추가 migration은 상태·본문을 유지하고 NULL snapshot을 보존하며 불완전한 새 snapshot을 거절한다") {
            PostgreSQLContainer("postgres:17-alpine").use { pg ->
                pg.start()
                fun migration(target: String) = Flyway.configure().dataSource(pg.jdbcUrl, pg.username, pg.password).locations("classpath:db/migration").target(target).load()
                migration("48").migrate()
                val jdbc = JdbcTemplate(DriverManagerDataSource(pg.jdbcUrl, pg.username, pg.password))
                val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('payload-upgrade',crypt('test-only',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
                val states = listOf("QUEUED", "RETRY_PENDING", "COMPLETED")
                val ids = states.map { state -> jdbc.queryForObject("INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at) VALUES (?,?,?,'기존 목록 원문','ALL_USERS',?,now()) RETURNING id", Long::class.java, staff, state, "a".repeat(64), state)!! }
                val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (850,'마이그레이션 검증','2390-01-01','2390-12-31') RETURNING id", Long::class.java)!!
                val post = jdbc.queryForObject("INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at) VALUES (?,?,'SESSION','GROUP','ALL_USERS','기존 공지 제목','본문',now(),now(),now()) RETURNING id", Long::class.java, generation, staff)!!
                val postJob = jdbc.queryForObject("INSERT INTO post_push_jobs(post_id,title_at_publish,status,created_at,recipient_count) VALUES (?,'기존 공지 제목','QUEUED',now(),0) RETURNING id", Long::class.java, post)!!
                migration("latest").migrate()
                jdbc.queryForObject("SELECT push_heading_at_publish FROM post_push_jobs WHERE id=?", String::class.java, postJob) shouldBe null
                jdbc.queryForObject("SELECT title_at_publish FROM post_push_jobs WHERE id=?", String::class.java, postJob) shouldBe "기존 공지 제목"
                shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE post_push_jobs SET push_heading_at_publish='부분값' WHERE id=?", postJob) }
                ids.zip(states).forEach { (id, state) ->
                    jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, id) shouldBe state
                    jdbc.queryForObject("SELECT content FROM notification_jobs WHERE id=?", String::class.java, id) shouldBe "기존 목록 원문"
                    jdbc.queryForObject("SELECT push_title FROM notification_jobs WHERE id=?", String::class.java, id) shouldBe null
                    shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE notification_jobs SET push_title='부분 스냅샷' WHERE id=?", id) }
                    jdbc.update("UPDATE notification_jobs SET push_title='제목',push_body='본문',navigation_target='NOTIFICATION_LIST' WHERE id=?", id)
                    shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE notification_jobs SET navigation_target='UNKNOWN' WHERE id=?", id) }
                }
            }
        }
    }
})
