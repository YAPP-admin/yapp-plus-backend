package backend.yappplus.post.persistence

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.post.AudienceGroup
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.Post
import backend.yappplus.post.application.PersistAdminPostCommand
import backend.yappplus.user.GenerationId
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import org.springframework.dao.DataIntegrityViolationException
import backend.yappplus.post.application.AdminPostPort
import backend.yappplus.post.application.AdminPostService
import backend.yappplus.post.application.CreateAdminPostCommand
import backend.yappplus.post.application.InspectedPostImage
import backend.yappplus.post.application.PostImageKeyGenerator
import backend.yappplus.post.application.PostImageStoragePort
import backend.yappplus.post.application.PostImageUploadStatus
import backend.yappplus.post.application.PresignedPostImageDownload
import backend.yappplus.post.application.PresignedPostImageUpload
import backend.yappplus.post.application.StoredPostImage
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [AdminPostPersistenceTestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"])
@ApplyExtension(SpringExtension::class)
internal class AdminPostImageIdempotencyConcurrencyTest @Autowired constructor(
    private val port: AdminPostPort,
    private val jdbc: JdbcTemplate,
    private val transactionManager: org.springframework.transaction.PlatformTransactionManager,
) : BehaviorSpec({
    given("같은 멱등 키와 이미지 키로 동시에 공지를 작성하면") {
        then("두 요청은 같은 공지 ID를 받고 공지 푸시 작업은 하나만 남긴다") {
            val seed = UUID.randomUUID().toString().replace("-", "").take(12)
            val now = Instant.parse("2026-11-02T12:00:00Z")
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",
                Long::class.java, "concurrent-$seed")!!
            val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                VALUES (?,?,?,?) RETURNING id""".trimIndent(), Long::class.java, 30000 + staff.toInt(), "경합 $seed",
                LocalDate.of(2300, 1, 1), LocalDate.of(2300, 6, 30))!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('경합 독자',?,'APPLE',?) RETURNING id""".trimIndent(), Long::class.java,
                "+8210" + (20000000 + staff).toString(), "concurrent-$seed")!!
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,?)",
                user, staff, Timestamp.from(now))
            val key = "post/$seed/image.jpg"
            val checksum = "A".repeat(43) + "="
            port.registerImage(StoredPostImage(key, generation, staff, "image.jpg", "image/jpeg", 3, checksum,
                PostImageUploadStatus.PENDING), now.plusSeconds(3600), now.plusSeconds(7200))
            val bothInspect = CountDownLatch(2)
            val releaseInspect = CountDownLatch(1)
            val storage = object : PostImageStoragePort {
                override fun presignPut(imageKey: String, contentType: String, checksumSha256: String,
                    ttl: java.time.Duration): PresignedPostImageUpload = error("unused")
                override fun inspect(imageKey: String): InspectedPostImage {
                    bothInspect.countDown()
                    check(releaseInspect.await(10, TimeUnit.SECONDS))
                    return InspectedPostImage("image/jpeg", 3, checksum)
                }
                override fun readPrefix(imageKey: String, maximumBytes: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
                override fun presignGet(imageKey: String, ttl: java.time.Duration): PresignedPostImageDownload = error("unused")
                override fun delete(imageKey: String) = Unit
            }
            val service = AdminPostService(port, storage, PostImageKeyGenerator { _, _ -> key }, Clock.fixed(now, ZoneOffset.UTC))
            val request = CreateAdminPostCommand(generation, staff, "same-$seed", PostCategoryCode.SESSION,
                GroupAudience(AudienceGroup.ALL_USERS), "경합 공지", "일반 텍스트 본문", listOf(key), null)
            Executors.newFixedThreadPool(2).use { pool ->
                val results = (1..2).map { pool.submit<Long> { service.create(request) } }
                check(bothInspect.await(10, TimeUnit.SECONDS))
                releaseInspect.countDown()
                val ids = results.map { it.get(15, TimeUnit.SECONDS) }
                ids.distinct().size shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE post_id=?", Long::class.java, ids.first()) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=? AND user_id=?", Long::class.java, ids.first(), user) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM post_images WHERE post_id=?", Long::class.java, ids.first()) shouldBe 1
            }
            jdbc.update("DELETE FROM post_image_uploads WHERE storage_key=?", key)
            jdbc.update("DELETE FROM post_images WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM post_push_recipients WHERE job_id IN (SELECT id FROM post_push_jobs WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?))", generation)
            jdbc.update("DELETE FROM post_push_jobs WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM post_creation_requests WHERE generation_id=?", generation)
            jdbc.update("DELETE FROM post_recipients WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM notification_recipients WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", generation)
            jdbc.update("DELETE FROM posts WHERE generation_id=?", generation)
            jdbc.update("DELETE FROM members WHERE user_id=?", user)
            jdbc.update("DELETE FROM users WHERE id=?", user)
            jdbc.update("DELETE FROM staff WHERE id=?", staff)
            jdbc.update("DELETE FROM generations WHERE id=?", generation)
        }
    }

    given("공지 알림 수신 기록 저장이 실패하면") {
        then("공지와 푸시 작업 및 멱등 요청을 함께 롤백한다") {
            val seed = UUID.randomUUID().toString().replace("-", "").take(12)
            val now = Instant.parse("2026-11-02T12:00:00Z")
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",
                Long::class.java, "rollback-$seed")!!
            val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                VALUES (?,?,?,?) RETURNING id""".trimIndent(), Long::class.java, 40000 + staff.toInt(), "롤백 $seed",
                LocalDate.of(2301, 1, 1), LocalDate.of(2301, 6, 30))!!
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('롤백 독자',?,'APPLE',?) RETURNING id""".trimIndent(), Long::class.java,
                "+8210" + (30000000 + staff).toString(), "rollback-$seed")!!
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,?)",
                user, staff, Timestamp.from(now))
            val constraint = "ck_notification_recipients_rollback_$staff"
            try {
                jdbc.execute("ALTER TABLE notification_recipients ADD CONSTRAINT $constraint CHECK (content_at_create IS NULL OR user_id <> $user)")
                val post = Post(generationId = GenerationId(generation), authorStaffId = StaffId(staff),
                    categoryCode = PostCategoryCode.SESSION, audience = GroupAudience(AudienceGroup.ALL_USERS),
                    title = "롤백 공지", contentMarkdown = "본문", createdAt = now, publishedAt = now)
                shouldThrow<DataIntegrityViolationException> {
                    port.create(PersistAdminPostCommand(post, "rollback-$seed", "a".repeat(64)))
                }
                jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE generation_id=?", Long::class.java, generation) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM post_creation_requests WHERE generation_id=?", Long::class.java, generation) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE post_id IN (SELECT id FROM posts WHERE generation_id=?)", Long::class.java, generation) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Long::class.java, user) shouldBe 0
            } finally {
                jdbc.execute("ALTER TABLE notification_recipients DROP CONSTRAINT IF EXISTS $constraint")
                jdbc.update("DELETE FROM members WHERE user_id=?", user)
                jdbc.update("DELETE FROM users WHERE id=?", user)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
                jdbc.update("DELETE FROM generations WHERE id=?", generation)
            }
        }
    }
    given("이전 본문 순서 방식으로 저장한 멱등 fingerprint") {
        then("무이미지와 같은 순서는 재생하고 과거 본문·배열 반대 순서는 409 오류로 구분한다") {
            org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult { tx ->
                try {
                    val seed=UUID.randomUUID().toString()
                    val now=Instant.parse("2026-11-02T12:00:00Z")
                    val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('password',gen_salt('bf',12))) RETURNING id",Long::class.java,"legacy-order-$seed")!!
                    val generation=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'이전 순서 검증','2370-01-01','2370-06-30') RETURNING id",Long::class.java,510000+staff.toInt())!!
                    val user=jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('이전 독자',?,'GOOGLE',?) RETURNING id",Long::class.java,
                        "+8210"+(10000000+staff%89999999).toString(),"legacy-order-$seed")!!
                    jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now())",user)
                    val unavailableStorage=object : PostImageStoragePort {
                        override fun presignPut(imageKey:String,contentType:String,checksumSha256:String,ttl:java.time.Duration):PresignedPostImageUpload=error("재생은 S3를 호출하지 않음")
                        override fun inspect(imageKey:String):InspectedPostImage=error("재생은 S3를 호출하지 않음")
                        override fun readPrefix(imageKey:String,maximumBytes:Int):ByteArray=error("재생은 S3를 호출하지 않음")
                        override fun presignGet(imageKey:String,ttl:java.time.Duration):PresignedPostImageDownload=error("재생은 S3를 호출하지 않음")
                        override fun delete(imageKey:String)=Unit
                    }
                    val service=AdminPostService(port,unavailableStorage,PostImageKeyGenerator { _,_->error("사용하지 않음") },Clock.fixed(now,ZoneOffset.UTC))
                    listOf("none","same","reversed").forEach { kind ->
                        val keys=if(kind=="none")emptyList()else listOf("post/$seed/$kind-first.jpg","post/$seed/$kind-second.jpg")
                        val body=if(keys.isEmpty())"일반 본문"else keys.joinToString("\n") { "![사진](post-image://$it)" }
                        keys.forEach { key -> port.registerImage(StoredPostImage(key,generation,staff,"photo.jpg","image/jpeg",3,("A".repeat(43)+"="),PostImageUploadStatus.PENDING),now.plusSeconds(300),now.plusSeconds(600)) }
                        val requestKeys=if(kind=="reversed")keys.reversed()else keys
                        val command=CreateAdminPostCommand(generation,staff,"legacy-$kind",PostCategoryCode.SESSION,GroupAudience(AudienceGroup.ALL_USERS),"과거 공지",body,requestKeys,null)
                        val legacyCanonical=listOf(generation,staff,"SESSION","GROUP:ALL_USERS","과거 공지",body,keys.joinToString(","),"").joinToString("\u001F")
                        val legacyFingerprint=java.security.MessageDigest.getInstance("SHA-256").digest(legacyCanonical.toByteArray(java.nio.charset.StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
                        val post=Post(generationId=GenerationId(generation),authorStaffId=StaffId(staff),categoryCode=PostCategoryCode.SESSION,
                            audience=command.audience,title=command.title,contentMarkdown=body,createdAt=now,publishedAt=now,
                            images=keys.mapIndexed { order,key -> backend.yappplus.post.PostImageMetadata(key,"photo.jpg","image/jpeg",3,order) })
                        val id=port.create(PersistAdminPostCommand(post,command.idempotencyKey,legacyFingerprint))
                        if(kind=="reversed") shouldThrow<backend.yappplus.post.application.PostIdempotencyConflictException> { service.create(command) }
                        else service.create(command) shouldBe id
                        jdbc.queryForObject("SELECT request_fingerprint FROM post_creation_requests WHERE post_id=?",String::class.java,id) shouldBe legacyFingerprint
                        jdbc.queryForList("SELECT storage_key FROM post_images WHERE post_id=? ORDER BY display_order",String::class.java,id) shouldBe keys
                        jdbc.queryForObject("SELECT count(*) FROM post_push_jobs WHERE post_id=?",Long::class.java,id) shouldBe 1
                    }
                } finally { tx.setRollbackOnly() }
            }
        }
    }

})
