package backend.yappplus.post.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.post.AssignmentAudience
import backend.yappplus.post.AudienceGroup
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.Post
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.application.AdminPostPort
import backend.yappplus.post.application.PersistAdminPostCommand
import backend.yappplus.post.application.PostIdempotencyConflictException
import backend.yappplus.post.application.UserPostAccessPort
import backend.yappplus.user.GenerationId
import backend.yappplus.user.Position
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
import org.springframework.core.io.ClassPathResource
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
    private val userPostPort: UserPostAccessPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("공지의 기수에 승인된 앱 STAFF가 소속된 경우") {
        then("일반 공지와 과제 공지의 수신자에 해당 기수 운영진만 추가한다") {
            val generationId = insertPostGeneration(jdbc, 461, LocalDate.of(2088, 1, 1))
            val otherGenerationId = insertPostGeneration(jdbc, 462, LocalDate.of(2089, 1, 1))
            val actorId = insertPostStaff(jdbc, "app-staff-post-actor")
            val staffId = insertPostUser(jdbc, "+821046100001", "app-staff-post-reader")
            val otherStaffId = insertPostUser(jdbc, "+821046100002", "other-app-staff-post-reader")
            listOf(staffId to generationId, otherStaffId to otherGenerationId).forEach { (userId, generation) ->
                approveMember(jdbc, userId, actorId)
                jdbc.update(
                    "INSERT INTO memberships (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at) VALUES (?, ?, 'STAFF', 'STAFF', 'PM', now(), now())",
                    userId, generation,
                )
            }
            val now = Instant.now()
            val audience = GroupAudience(AudienceGroup.PLAYER)
            val post = Post(
                generationId = GenerationId(generationId), authorStaffId = StaffId(actorId),
                categoryCode = PostCategoryCode.SESSION, audience = audience, title = "운영진 열람 공지",
                contentMarkdown = "본문", createdAt = now, publishedAt = now,
            )
            val newId = port.create(PersistAdminPostCommand(post, "idem-app-staff", "b".repeat(64)))
            val oldId = jdbc.queryForObject(
                """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, audience_group,
                   title, content_markdown, published_at) VALUES (?, ?, 'OPERATION', 'GROUP', 'PLAYER', '기존 공지', '본문', now())
                   RETURNING id""", Long::class.java, generationId, actorId,
            )!!
            userPostPort.canRead(staffId, oldId) shouldBe false
            val migration = ClassPathResource(
                "db/migration/V53__include_app_staff_in_existing_player_posts.sql",
            ).inputStream.bufferedReader().use { it.readText() }
            repeat(2) { jdbc.execute(migration) }

            listOf(newId, oldId).forEach { id ->
                userPostPort.canRead(staffId, id) shouldBe true
                userPostPort.canRead(otherStaffId, id) shouldBe false
                port.findPostDetail(generationId, id)?.recipientCount shouldBe 1
            }
            val assignmentAudience = AssignmentAudience(setOf(Position.DESIGN))
            port.findEligibleRecipients(generationId, assignmentAudience).map { it.userId } shouldBe listOf(staffId)
            val assignmentId = jdbc.queryForObject(
                """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind,
                   title, content_markdown, published_at) VALUES (?, ?, 'ASSIGNMENT', 'POSITIONS', '기존 과제', '본문', now())
                   RETURNING id""", Long::class.java, generationId, actorId,
            )!!
            jdbc.update("INSERT INTO post_audience_positions (post_id, position) VALUES (?, 'DESIGN')", assignmentId)
            val assignmentMigration = ClassPathResource(
                "db/migration/V54__include_app_staff_in_existing_assignment_posts.sql",
            ).inputStream.bufferedReader().use { it.readText() }
            userPostPort.canRead(staffId, assignmentId) shouldBe false
            repeat(2) { jdbc.execute(assignmentMigration) }
            userPostPort.canRead(staffId, assignmentId) shouldBe true
            userPostPort.canRead(otherStaffId, assignmentId) shouldBe false
            jdbc.queryForObject("SELECT count(*) FROM post_recipients WHERE post_id = ?", Long::class.java, assignmentId) shouldBe 1L
        }
    }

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

        `when`("과제 공지에 여러 Position과 이미지가 있고 읽음 처리자가 탈퇴하면") {
            val assignmentId = jdbc.queryForObject(
                """INSERT INTO posts (generation_id, author_staff_id, category_code, audience_kind, title,
                    content_markdown, published_at, created_at, updated_at)
                    VALUES (?, ?, 'ASSIGNMENT', 'POSITIONS', '과제', '과제 본문', ?, ?, ?) RETURNING id""".trimIndent(),
                Long::class.java, generationId, actorId, java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now),
            )!!
            jdbc.update("INSERT INTO assignment_post_details (post_id, generation_id, deadline_date, submission_url, submission_link_text) VALUES (?, ?, ?, 'https://submit.example.test', '제출하기')",
                assignmentId, generationId, LocalDate.of(2026, 10, 30))
            jdbc.update("INSERT INTO post_audience_positions (post_id, position) VALUES (?, 'PM'), (?, 'DESIGN')", assignmentId, assignmentId)
            jdbc.update("INSERT INTO post_recipients (post_id, user_id, name_at_publish) VALUES (?, ?, '독자')", assignmentId, playerId)
            jdbc.update("INSERT INTO post_images (post_id, storage_key, original_filename, content_type, size_bytes, display_order) VALUES (?, 'test-detail-image-2', 'b.png', 'image/png', 20, 2), (?, 'test-detail-image-1', 'a.png', 'image/png', 10, 1)", assignmentId, assignmentId)
            jdbc.update("INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, ?)", assignmentId, playerId, java.sql.Timestamp.from(now))
            val detail = userPostPort.findVisibleDetail(playerId, assignmentId)!!

            then("이미지와 Position 중복 없이 현재 독자의 읽음 수를 반환한다") {
                detail.assignment!!.positions shouldBe listOf("DESIGN", "PM")
                detail.assignment!!.submissionUrl shouldBe "https://submit.example.test"
                detail.images.map { it.displayOrder } shouldBe listOf(1, 2)
                detail.readCount shouldBe 1
                detail.read shouldBe true
            }
            then("상세 GET은 읽음 기록을 변경하지 않는다") {
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, assignmentId) shouldBe 1
            }
        }

        then("ALL_USERS는 Membership이 없는 승인 Member도 포함하고 Staff는 제외한다") {
            port.findEligibleRecipients(generationId, GroupAudience(AudienceGroup.ALL_USERS)).map { it.userId } shouldBe
                listOf(playerId, approvedWithoutMembershipId)
        }

        `when`("동일한 멱등 키와 payload로 두 번 생성하면") {
            val command = PersistAdminPostCommand(post, "idem-1", "a".repeat(64))
            val first = port.create(command)
            val second = port.create(command)

            then("같은 공지를 반환하고 수신자를 한 번만 snapshot한다") {
                first shouldBe second
                port.findPostList(generationId, null, null, 20).first { it.postId == first }.recipientCount shouldBe 1
                port.findRecipients(generationId, first, null, now.plusSeconds(1), 20).single().userId shouldBe playerId
                jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE post_id=?", Long::class.java, first) shouldBe 1
                jdbc.queryForObject("""SELECT COUNT(*) FROM post_push_recipients r JOIN post_push_jobs j ON j.id=r.job_id
                    WHERE j.post_id=?""".trimIndent(), Long::class.java, first) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs", Long::class.java) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, first, playerId) shouldBe 1
            }

            then("같은 키에 다른 payload fingerprint는 충돌한다") {
                shouldThrow<PostIdempotencyConflictException> {
                    port.create(command.copy(requestFingerprint = "b".repeat(64)))
                }
            }
        }

        `when`("ALL_USERS 공지를 게시한 뒤 신규 회원이 승인되고 기존 수신자가 전역 탈퇴하면") {
            val dynamic = post.copy(audience = GroupAudience(AudienceGroup.ALL_USERS))
            val postId = port.create(PersistAdminPostCommand(dynamic, "idem-dynamic", "c".repeat(64)))
            val laterId = insertPostUser(jdbc, "+821040100004", "later-approved")
            jdbc.update("INSERT INTO members (user_id, review_status) VALUES (?, 'PENDING')", laterId)
            userPostPort.canRead(laterId, postId) shouldBe false
            jdbc.update("UPDATE members SET review_status = 'APPROVED', review_source = 'STAFF', role = 'PLAYER', reviewed_by_staff_id = ?, reviewed_at = CURRENT_TIMESTAMP WHERE user_id = ?", actorId, laterId)
            jdbc.update("INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, ?)", postId, laterId, java.sql.Timestamp.from(now))
            jdbc.update("INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, ?)", postId, playerId, java.sql.Timestamp.from(now))
            jdbc.update("UPDATE users SET name = '현재 이름' WHERE id = ?", approvedWithoutMembershipId)
            insertPlayerMembership(jdbc, approvedWithoutMembershipId, generationId)
            jdbc.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = ?", playerId)

            then("신규 승인자의 과거 공지 열람·읽음과 현재 수신자 집계가 일치한다") {
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=?", Long::class.java, postId) shouldBe 2
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, postId, laterId) shouldBe 0
                userPostPort.canRead(laterId, postId) shouldBe true
                userPostPort.canRead(playerId, postId) shouldBe false
                val detail = userPostPort.findVisibleDetail(laterId, postId) ?: error("승인된 사용자의 상세가 누락됨")
                detail.readCount shouldBe 1
                detail.read shouldBe true
                detail.assignment shouldBe null
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, postId) shouldBe 2
                userPostPort.findVisibleDetail(playerId, postId) shouldBe null
                val page = userPostPort.findVisiblePage(laterId, null, null, 21)
                page.items.map { it.postId } shouldBe listOf(postId)
                page.totalPostCount shouldBe 1
                val recipients = port.findRecipientPage(generationId, postId, null, now.plusSeconds(1), 21)
                recipients.recipientCount shouldBe 2
                recipients.readCount shouldBe 1
                recipients.items.map { it.userId } shouldBe listOf(laterId, approvedWithoutMembershipId)
                recipients.items.first().generationNumber shouldBe null
                recipients.items.last().name shouldBe "현재 이름"
                recipients.items.last().generationNumber shouldBe 401
                recipients.items.last().position shouldBe backend.yappplus.user.Position.PM
                port.findPostDetail(generationId, postId)?.readCount shouldBe 1
                port.findPostList(generationId, null, null, 20).first { it.postId == postId }.recipientCount shouldBe 2
                port.findPostList(generationId, null, null, 20).first { it.postId == postId }.readCount shouldBe 1
            }

            then("빈 수신자 페이지에서도 같은 요청의 전체 수와 읽음 수를 유지한다") {
                val emptyPage = port.findRecipientPage(
                    generationId, postId,
                    backend.yappplus.post.application.RecipientCursor(generationId, postId, now.plusSeconds(1), null, Long.MAX_VALUE),
                    now.plusSeconds(1), 21,
                )
                emptyPage.items shouldBe emptyList()
                emptyPage.recipientCount shouldBe 2
                emptyPage.readCount shouldBe 1
            }
        }

        `when`("Membership이 없는 승인 회원의 ALL_USERS 공지 푸시 작업을 만들면") {
            val memberlessId = insertPostUser(jdbc, "+821040100099", "push-memberless")
            approveMember(jdbc, memberlessId, actorId)
            val dynamic = post.copy(audience = GroupAudience(AudienceGroup.ALL_USERS))
            val postId = port.create(PersistAdminPostCommand(dynamic, "idem-push-all-users", "e".repeat(64)))
            then("발행 당시 열람 가능한 회원만 푸시 수신자로 저장하고 나중에 승인된 회원은 추가하지 않는다") {
                val users = jdbc.query("""SELECT r.user_id FROM post_push_recipients r JOIN post_push_jobs j ON j.id=r.job_id
                    WHERE j.post_id=? ORDER BY r.user_id""".trimIndent(), { rs, _ -> rs.getLong(1) }, postId)
                (memberlessId in users) shouldBe true
                jdbc.update("UPDATE users SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", memberlessId)
                val nextId = port.create(PersistAdminPostCommand(dynamic, "idem-push-after-delete", "f".repeat(64)))
                jdbc.query("""SELECT r.user_id FROM post_push_recipients r JOIN post_push_jobs j ON j.id=r.job_id
                    WHERE j.post_id=? ORDER BY r.user_id""".trimIndent(), { rs, _ -> rs.getLong(1) }, nextId) shouldBe users.filterNot { it == memberlessId }
            }
        }

        `when`("발행 당시 PLAYER 수신자가 모든 기수에서 탈퇴하면") {
            val postId = port.create(PersistAdminPostCommand(post, "idem-static", "d".repeat(64)))
            val recipientId = jdbc.queryForObject("SELECT user_id FROM post_recipients WHERE post_id=?", Long::class.java, postId)!!
            jdbc.update("INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, ?)",
                postId, recipientId, java.sql.Timestamp.from(now))
            then("수신자 snapshot을 보존하면서 목록과 공통 열람에서 제외한다") {
                jdbc.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = ?", recipientId)
                userPostPort.canRead(recipientId, postId) shouldBe false
                userPostPort.findVisibleDetail(recipientId, postId) shouldBe null
                userPostPort.findVisiblePage(recipientId, null, null, 21).totalPostCount shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM post_recipients WHERE post_id = ?", Long::class.java, postId) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=?", Long::class.java, postId) shouldBe 1
                port.findPostDetail(generationId, postId)?.recipientCount shouldBe 0
                port.findPostDetail(generationId, postId)?.readCount shouldBe 0
                port.findRecipients(generationId, postId, null, now.plusSeconds(1), 20) shouldBe emptyList()
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, postId) shouldBe 1
            }
        }

        `when`("이미지와 읽음 기록이 있는 공지를 삭제하면") {
            val postId = port.create(PersistAdminPostCommand(post, "idem-delete", "e".repeat(64)))
            val imageKey = "posts/$generationId/delete-image.png"
            jdbc.update(
                "INSERT INTO post_images (post_id, storage_key, original_filename, content_type, size_bytes, display_order) VALUES (?, ?, 'delete-image.png', 'image/png', 10, 0)",
                postId, imageKey,
            )
            jdbc.update("INSERT INTO post_acknowledgements (post_id, user_id, acknowledged_at) VALUES (?, ?, ?)",
                postId, playerId, java.sql.Timestamp.from(now))

            then("재삭제는 같은 작업을 유지하고 공지 조회는 모두 차단하되 감사 기록은 남긴다") {
                val first = port.deletePost(generationId, postId, actorId, now)
                port.deletePost(generationId, postId, actorId, now.plusSeconds(1)) shouldBe emptyList()
                jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE post_id=?", String::class.java, postId) shouldBe "CANCELED"
                first.map { it.imageKey } shouldBe listOf(imageKey)
                port.claimPostImageDeletionJobs(now, 10) shouldBe emptyList()
                port.markPostImageDeletionFailed(imageKey, now)
                port.countFailedPostImageDeletionJobs() shouldBe 1
                port.claimPostImageDeletionJobs(now.plusSeconds(299), 10) shouldBe emptyList()
                port.claimPostImageDeletionJobs(now.plusSeconds(300), 10).map { it.imageKey } shouldBe listOf(imageKey)
                port.markPostImageDeletionChecked(imageKey, now.plusSeconds(300), now.plusSeconds(86_400))
                port.countFailedPostImageDeletionJobs() shouldBe 0
                port.findPost(generationId, postId) shouldBe null
                port.findPostDetail(generationId, postId) shouldBe null
                port.findPostList(generationId, null, null, 20).any { it.postId == postId } shouldBe false
                userPostPort.canRead(playerId, postId) shouldBe false
                userPostPort.findVisibleDetail(playerId, postId) shouldBe null
                userPostPort.findVisiblePage(playerId, null, null, 21).totalPostCount shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM post_recipients WHERE post_id = ?", Long::class.java, postId) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?", Long::class.java, postId) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM post_images WHERE post_id = ?", Long::class.java, postId) shouldBe 1
                shouldThrow<PostIdempotencyConflictException> {
                    port.findCreatedPostId(generationId, actorId, "idem-delete", "e".repeat(64))
                }
            }
        }

        `when`("게시 시각이 같은 공지 21건을 여러 기수에 게시하면") {
            val otherGenerationId = jdbc.queryForObject(
                "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (402, '402기', ?, ?) RETURNING id",
                Long::class.java, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 6, 30),
            )!!
            val otherAudience = GroupAudience(AudienceGroup.ALL_USERS)
            val ids = (1..21).map { number ->
                val targetGeneration = if (number % 2 == 0) otherGenerationId else generationId
                val nextPost = post.copy(generationId = GenerationId(targetGeneration), audience = otherAudience,
                    categoryCode = PostCategoryCode.OPERATION, title = "공지 $number")
                port.create(PersistAdminPostCommand(nextPost, "page-$number", number.toString().padStart(64, 'a')))
            }
            then("ID 역순으로 누락 없이 두 페이지를 반환하고 전체 건수를 유지한다") {
                val first = userPostPort.findVisiblePage(approvedWithoutMembershipId, PostCategoryCode.OPERATION, null, 20)
                val second = userPostPort.findVisiblePage(approvedWithoutMembershipId, PostCategoryCode.OPERATION,
                    backend.yappplus.post.application.UserPostCursor(approvedWithoutMembershipId, "OPERATION", now, first.items.last().postId), 20)
                first.items.map { it.postId } shouldBe ids.sortedDescending().take(20)
                second.items.map { it.postId } shouldBe ids.sortedDescending().drop(20)
                first.totalPostCount shouldBe 21
                second.totalPostCount shouldBe 21
            }
        }

        then("읽음 수신자 FK만 제거하고 공지와 사용자 FK는 유지한다") {
            val constraints = jdbc.queryForList(
                "SELECT conname FROM pg_constraint WHERE conrelid = 'post_acknowledgements'::regclass", String::class.java,
            )
            ("fk_post_acknowledgements_recipient" in constraints) shouldBe false
            ("fk_post_acknowledgements_post" in constraints) shouldBe true
            ("fk_post_acknowledgements_user" in constraints) shouldBe true
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(AdminPostPersistenceAdapter::class, UserPostPersistenceAdapter::class)
internal class AdminPostPersistenceTestApplication {
    @org.springframework.context.annotation.Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertPostGeneration(jdbc: JdbcTemplate, number: Int, start: LocalDate = LocalDate.of(2026, 1, 1)): Long = jdbc.queryForObject(
    "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
    Long::class.java, number, "${number}기", start, start.plusMonths(6).minusDays(1),
)!!

private fun insertPostUser(jdbc: JdbcTemplate, phone: String, subject: String): Long = jdbc.queryForObject(
    "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'APPLE', ?) RETURNING id",
    Long::class.java, subject, phone, subject,
)!!

private fun insertPostStaff(jdbc: JdbcTemplate, loginId: String): Long = jdbc.queryForObject(
    "INSERT INTO staff (login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
    Long::class.java,
    loginId,
)!!

private fun approveMember(jdbc: JdbcTemplate, userId: Long, reviewerId: Long) {
    jdbc.update(
        """INSERT INTO members (user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
            VALUES (?, 'APPROVED', 'STAFF', 'PLAYER', ?, CURRENT_TIMESTAMP)""".trimIndent(),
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
