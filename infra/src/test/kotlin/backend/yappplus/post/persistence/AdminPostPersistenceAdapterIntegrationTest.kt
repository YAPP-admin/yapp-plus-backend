package backend.yappplus.post.persistence

import backend.yappplus.post.AudienceGroup
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.Post
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.application.AdminPostPort
import backend.yappplus.post.application.PersistAdminPostCommand
import backend.yappplus.post.application.PostIdempotencyConflictException
import backend.yappplus.user.GenerationId
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.LocalDate

@SpringBootTest(
    classes = [AdminPostPersistenceTestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class AdminPostPersistenceAdapterIntegrationTest @Autowired constructor(
    private val port: AdminPostPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("승인된 PLAYER가 있는 기수") {
        val generationId = insertPostGeneration(jdbc, 401)
        val actorId = insertPostStaff(jdbc, "post-actor")
        val playerId = insertPostUser(jdbc, "+821040100002", "post-player")
        approveMember(jdbc, playerId, actorId)
        insertPlayerMembership(jdbc, playerId, generationId)
        val approvedWithoutMembershipId = insertPostUser(jdbc, "+821040100003", "approved-without-membership")
        approveMember(jdbc, approvedWithoutMembershipId, actorId)
        val audience = GroupAudience(AudienceGroup.PLAYER)
        val recipients = port.findEligibleRecipients(generationId, audience)
        val now = Instant.parse("2026-10-18T03:00:00Z")
        val post = Post(
            generationId = GenerationId(generationId),
            authorStaffId = StaffId(actorId),
            categoryCode = PostCategoryCode.SESSION,
            audience = audience,
            title = "공지",
            contentMarkdown = "본문",
            createdAt = now,
            publishedAt = now,
        )

        then("ALL_USERS는 Membership이 있는 일반 User만 포함하고 Staff와 Membership 없는 승인 Member를 제외한다") {
            port.findEligibleRecipients(generationId, GroupAudience(AudienceGroup.ALL_USERS)).map { it.userId } shouldBe
                listOf(playerId)
        }

        `when`("동일한 멱등 키와 payload로 두 번 생성하면") {
            val command = PersistAdminPostCommand(post, "idem-1", "a".repeat(64), recipients)
            val first = port.create(command)
            val second = port.create(command)

            then("같은 공지를 반환하고 수신자를 한 번만 snapshot한다") {
                first shouldBe second
                port.findPostList(generationId, null, null, 20).single().recipientCount shouldBe 1
                port.findRecipients(generationId, first, null, now.plusSeconds(1), 20).single().userId shouldBe playerId
            }

            then("같은 키에 다른 payload fingerprint는 충돌한다") {
                shouldThrow<PostIdempotencyConflictException> {
                    port.create(command.copy(requestFingerprint = "b".repeat(64)))
                }
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(AdminPostPersistenceAdapter::class)
internal class AdminPostPersistenceTestApplication {
    @org.springframework.context.annotation.Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertPostGeneration(jdbc: JdbcTemplate, number: Int): Long = jdbc.queryForObject(
    "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
    Long::class.java, number, "${number}기", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30),
)!!

private fun insertPostUser(jdbc: JdbcTemplate, phone: String, subject: String): Long = jdbc.queryForObject(
    "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'APPLE', ?) RETURNING id",
    Long::class.java, subject, phone, subject,
)!!

private fun insertPostStaff(jdbc: JdbcTemplate, loginId: String): Long = jdbc.queryForObject(
    "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
    Long::class.java,
    loginId,
)!!

private fun approveMember(jdbc: JdbcTemplate, userId: Long, reviewerId: Long) {
    jdbc.update(
        """INSERT INTO members (user_id, review_status, role, reviewed_by_staff_id, reviewed_at)
            VALUES (?, 'APPROVED', 'PLAYER', ?, CURRENT_TIMESTAMP)""".trimIndent(),
        userId, reviewerId,
    )
}

private fun insertPlayerMembership(jdbc: JdbcTemplate, userId: Long, generationId: Long) {
    jdbc.update(
        """INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at)
            VALUES (?, ?, 'PLAYER', 'PLAYER', 'PM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""".trimIndent(),
        userId, generationId,
    )
}
