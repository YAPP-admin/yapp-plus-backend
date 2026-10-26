package backend.yappplus.post.persistence

import backend.yappplus.post.application.UserPostAcknowledgementPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

@SpringBootTest(
    classes = [AdminPostPersistenceTestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Import(UserPostAcknowledgementAdapter::class)
@ApplyExtension(SpringExtension::class)
internal class UserPostAcknowledgementAdapterIntegrationTest @Autowired constructor(
    private val port: UserPostAcknowledgementPort,
    private val jdbc: JdbcTemplate,
    private val dataSource: DataSource,
) : BehaviorSpec({
    given("발행 당시 수신자와 신규 승인 회원이 있는 공지") {
        val marker = UUID.randomUUID().toString().replace("-", "").take(12)
        val staffId = jdbc.queryForObject(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "ack-$marker",
        )!!
        val generationId = jdbc.queryForObject(
            "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
            Long::class.java, 7000 + (staffId % 1000).toInt(), "읽음 $marker", LocalDate.of(2090, 1, 1), LocalDate.of(2090, 6, 30),
        )!!
        fun user(suffix: Int, approved: Boolean): Long {
            val id = jdbc.queryForObject(
                "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'KAKAO', ?) RETURNING id",
                Long::class.java, "독자 $suffix", "+8210${(staffId * 10 + suffix).toString().padStart(8, '0')}", "ack-$marker-$suffix",
            )!!
            if (approved) {
                jdbc.update(
                    "INSERT INTO members (user_id, review_status, role, reviewed_by_staff_id, reviewed_at) VALUES (?, 'APPROVED', 'PLAYER', ?, CURRENT_TIMESTAMP)",
                    id, staffId,
                )
            } else {
                jdbc.update("INSERT INTO members (user_id, review_status) VALUES (?, 'PENDING')", id)
            }
            return id
        }
        val reader = user(1, true)
        val pending = user(2, false)
        val staticRecipient = user(3, true)
        val outsider = user(4, true)
        val now = Timestamp.from(Instant.now())
        fun post(audience: String): Long = jdbc.queryForObject(
            """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group,
                title, content_markdown, published_at, created_at, updated_at)
                VALUES (?, ?, 'SESSION', 'GROUP', ?, '공지', '본문', ?, ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, staffId, audience, now, now, now,
        )!!
        val dynamicPost = post("ALL_USERS")
        val staticPost = post("PLAYER")
        jdbc.update("INSERT INTO post_recipients (post_id, user_id, name_at_publish) VALUES (?, ?, '독자')", staticPost, staticRecipient)

        then("Membership이 없어도 승인 회원의 과거 전체 공지만 기록하고 비수신자는 거부한다") {
            port.acknowledge(reader, dynamicPost) shouldBe true
            port.acknowledge(pending, dynamicPost) shouldBe false
            port.acknowledge(reader, staticPost) shouldBe false
            port.acknowledge(outsider, staticPost) shouldBe false
            port.acknowledge(staticRecipient, staticPost) shouldBe true
            port.acknowledge(reader, Long.MAX_VALUE) shouldBe false
        }

        then("같은 회원이 반복 요청해도 최초 읽은 시각을 보존한다") {
            val repeatPost = post("ALL_USERS")
            port.acknowledge(reader, repeatPost) shouldBe true
            val first = jdbc.queryForObject(
                "SELECT acknowledged_at FROM post_acknowledgements WHERE post_id = ? AND user_id = ?",
                Timestamp::class.java, repeatPost, reader,
            )!!
            port.acknowledge(reader, repeatPost) shouldBe true
            jdbc.queryForObject(
                "SELECT acknowledged_at FROM post_acknowledgements WHERE post_id = ? AND user_id = ?",
                Timestamp::class.java, repeatPost, reader,
            ) shouldBe first
        }

        then("읽음 이력이 있는 회원의 모든 Membership이 WITHDRAWN이면 거부하고 재가입 후 최초 시각을 보존한다") {
            port.acknowledge(reader, dynamicPost) shouldBe true
            jdbc.update(
                """INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at, withdrawn_at)
                    VALUES (?, ?, 'PLAYER', 'WITHDRAWN', 'PM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""".trimIndent(),
                reader, generationId,
            )
            port.acknowledge(reader, dynamicPost) shouldBe false
            jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ? AND user_id = ?", Long::class.java, dynamicPost, reader) shouldBe 1
            val first = jdbc.queryForObject("SELECT acknowledged_at FROM post_acknowledgements WHERE post_id = ? AND user_id = ?", Timestamp::class.java, dynamicPost, reader)
            val otherGenerationId = jdbc.queryForObject(
                "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
                Long::class.java, 8000 + (staffId % 1000).toInt(), "다른 기수 $marker", LocalDate.of(2091, 1, 1), LocalDate.of(2091, 6, 30),
            )!!
            jdbc.update(
                """INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at)
                    VALUES (?, ?, 'PLAYER', 'PLAYER', 'PM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""".trimIndent(),
                reader, otherGenerationId,
            )
            port.acknowledge(reader, dynamicPost) shouldBe true
            jdbc.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = ? AND generation_id = ?", reader, otherGenerationId)
            port.acknowledge(reader, dynamicPost) shouldBe false
            jdbc.update("UPDATE memberships SET status = 'PLAYER', withdrawn_at = NULL WHERE user_id = ?", reader)
            port.acknowledge(reader, dynamicPost) shouldBe true
            jdbc.queryForObject("SELECT acknowledged_at FROM post_acknowledgements WHERE post_id = ? AND user_id = ?", Timestamp::class.java, dynamicPost, reader) shouldBe first
        }

        then("서로 다른 연결에서 같은 회원의 요청이 동시에 들어와도 읽음 행은 한 건이다") {
            val concurrentPost = post("ALL_USERS")
            val pool = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val requests = (1..2).map {
                    pool.submit<Boolean> {
                        start.await(5, TimeUnit.SECONDS)
                        port.acknowledge(outsider, concurrentPost)
                    }
                }
                start.countDown()
                requests.map { it.get(10, TimeUnit.SECONDS) } shouldBe listOf(true, true)
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ? AND user_id = ?", Long::class.java, concurrentPost, outsider) shouldBe 1
            } finally {
                pool.shutdownNow()
            }
        }

        then("읽음 문장 시작 후 탈퇴가 커밋되면 시작 시점 권한으로 완료하고 다음 요청은 거부한다") {
            val raceReader = user(5, true)
            val racePost = post("ALL_USERS")
            jdbc.update(
                """INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at)
                    VALUES (?, ?, 'PLAYER', 'PLAYER', 'PM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""".trimIndent(),
                raceReader, generationId,
            )
            val pool = Executors.newSingleThreadExecutor()
            dataSource.connection.use { blocker ->
                blocker.autoCommit = false
                try {
                    blocker.prepareStatement(
                        "INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, statement_timestamp())",
                    ).use { insert ->
                        insert.setLong(1, racePost)
                        insert.setLong(2, raceReader)
                        insert.executeUpdate()
                    }
                    val attempt = pool.submit<Boolean> { port.acknowledge(raceReader, racePost) }
                    val blocked = (1..250).any {
                        val waiting = jdbc.queryForObject(
                            """SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                WHERE pid <> pg_backend_pid() AND wait_event_type = 'Lock'
                                  AND query LIKE 'WITH viewer AS (SELECT%'
                                  AND query LIKE '%post_acknowledgements%')""".trimIndent(),
                            Boolean::class.java,
                        ) ?: false
                        if (!waiting) Thread.sleep(20)
                        waiting
                    }
                    blocked shouldBe true
                    jdbc.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = ?", raceReader)
                    blocker.commit()
                    attempt.get(10, TimeUnit.SECONDS) shouldBe true
                    port.acknowledge(raceReader, racePost) shouldBe false
                    jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ? AND user_id = ?", Long::class.java, racePost, raceReader) shouldBe 1
                } finally {
                    blocker.rollback()
                    pool.shutdownNow()
                }
            }
        }
    }
})
