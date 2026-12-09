package backend.yappplus.post

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate
import java.time.Instant
import java.sql.Timestamp
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminPostPushAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
    private val mapper: tools.jackson.databind.ObjectMapper,
) : BehaviorSpec({
    given("승인된 독자가 있는 공지를 Staff가 최초 작성하면") {
        then("HTTP 재요청·수정은 푸시를 중복 생성하지 않고 삭제는 대기 푸시를 중단한다") {
            val marker = UUID.randomUUID().toString().replace("-", "").take(10)
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",
                Long::class.java, "post-push-$marker")!!
            val year = 2200 + (staff % 200).toInt()
            val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                VALUES (?,?,?,?) RETURNING id""".trimIndent(), Long::class.java, 20000 + staff.toInt(), "푸시 인수 $marker",
                LocalDate.of(year, 1, 1), LocalDate.of(year, 6, 30))!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('푸시 독자',?,'APPLE',?) RETURNING id""".trimIndent(), Long::class.java,
                "+8210" + (10000000 + (staff % 89999999)).toString(), "push-$marker")!!
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,CURRENT_TIMESTAMP)", user, staff)
            val userToken = "post-inbox-$marker"
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), UUID.randomUUID(), user,
                MessageDigest.getInstance("SHA-256").digest(userToken.toByteArray()).joinToString("") { "%02x".format(it) },
                "a".repeat(64), Timestamp.from(Instant.now().plusSeconds(3600)), Timestamp.from(Instant.now().plusSeconds(7200)))
            val token = staffAuth.login(StaffLoginCommand("post-push-$marker", "secret")).accessToken
            val priorGeneralRecipients = jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE job_id IS NOT NULL", Long::class.java)!!
            val path = "/api/admin/generations/$generation/posts"
            val body = """{"type":"SESSION","audience":{"type":"GROUP","target":"ALL_USERS"},"title":"첫 공지","contentMarkdown":"본문","imageKeys":[]}"""
            val first = mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .header("Idempotency-Key", "same-$marker").contentType("application/json").content(body))
                .andExpect(status().isCreated).andReturn()
            val postId = mapper.readTree(first.response.contentAsString).get("postId").asLong()
            mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .header("Idempotency-Key", "same-$marker").contentType("application/json").content(body))
                .andExpect(status().isCreated)
            jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE post_id=?", Long::class.java, postId) shouldBe 1
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE job_id IS NOT NULL", Long::class.java) shouldBe priorGeneralRecipients
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, postId, user) shouldBe 1
            val inbox = mvc.perform(get("/api/users/me/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $userToken"))
                .andExpect(status().isOk).andReturn()
            val notification = mapper.readTree(inbox.response.contentAsString).path("items").first { it.path("postId").asLong() == postId }
            notification.path("type").asText() shouldBe "POST"
            notification.path("content").asText() shouldBe "새 공지가 올라왔어요. 게시판을 확인해 주세요."
            mvc.perform(patch("$path/$postId").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .contentType("application/json").content("""{"title":"수정 공지","contentMarkdown":"본문","imageKeys":[]}"""))
                .andExpect(status().isOk)
            jdbc.queryForObject("SELECT title_at_publish FROM post_push_jobs WHERE post_id=?", String::class.java, postId) shouldBe "첫 공지"
            jdbc.queryForObject("SELECT push_heading_at_publish FROM post_push_jobs WHERE post_id=?", String::class.java, postId) shouldBe "새 세션 공지가 올라왔어요"
            jdbc.queryForObject("SELECT push_body_at_publish FROM post_push_jobs WHERE post_id=?", String::class.java, postId) shouldBe "첫 공지"
            notification.path("navigationTarget").asText() shouldBe "POST_DETAIL"
            mvc.perform(delete("$path/$postId").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT status FROM post_push_jobs WHERE post_id=?", String::class.java, postId) shouldBe "CANCELED"
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, postId, user) shouldBe 1

            val start = CountDownLatch(1)
            Executors.newFixedThreadPool(2).use { pool ->
                val responses = (1..2).map {
                    pool.submit<Long> {
                        start.await(5, TimeUnit.SECONDS)
                        val response = mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                            .header("Idempotency-Key", "parallel-$marker").contentType("application/json").content(body))
                            .andExpect(status().isCreated).andReturn()
                        mapper.readTree(response.response.contentAsString).get("postId").asLong()
                    }
                }
                start.countDown()
                val ids = responses.map { it.get(10, TimeUnit.SECONDS) }
                ids.distinct().size shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE post_id=?", Long::class.java, ids.first()) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, ids.first(), user) shouldBe 1
            }
            jdbc.update("DELETE FROM notification_recipients WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM post_push_recipients WHERE job_id IN (SELECT id FROM post_push_jobs WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?))", generation)
            jdbc.update("DELETE FROM post_push_jobs WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM post_creation_requests WHERE generation_id=?", generation)
            jdbc.update("DELETE FROM post_recipients WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM posts WHERE generation_id=?", generation)
            jdbc.update("DELETE FROM members WHERE user_id=?", user)
            jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
            jdbc.update("DELETE FROM users WHERE id=?", user)
            jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
            jdbc.update("DELETE FROM staff WHERE id=?", staff)
            jdbc.update("DELETE FROM generations WHERE id=?", generation)
        }
    }
})
