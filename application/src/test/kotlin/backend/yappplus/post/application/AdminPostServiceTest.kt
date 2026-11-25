package backend.yappplus.post.application

import backend.yappplus.post.AudienceGroup
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.Post
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.PostImageMetadata
import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AdminPostServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-18T03:00:00Z")

    given("수신자가 있는 공지 작성") {
        val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
        val service = service(port, now)

        `when`("SESSION 공지를 생성하면") {
            val postId = service.create(createCommand())

            then("생성 시각과 게시 시각을 동일하게 저장한다") {
                postId shouldBe 100L
                port.created!!.post.createdAt shouldBe now
                port.created!!.post.publishedAt shouldBe now
            }
        }
    }

    given("수신자가 없는 공지 작성") {
        val service = service(FakeAdminPostPort(), now)

        `when`("공지를 생성하면") {
            then("빈 대상 오류로 거부한다") {
                shouldThrow<EmptyPostAudienceException> { service.create(createCommand()) }
            }
        }
    }

    given("같은 Idempotency-Key의 선행 요청이 이미지 검증 중 먼저 완료되면") {
        val base = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
        val port = object : AdminPostPort by base {
            override fun findCreatedPostId(generationId: Long, actorStaffId: Long, idempotencyKey: String, requestFingerprint: String): Long? = null
            override fun findImagesForUpdate(imageKeys: Set<String>): List<StoredPostImage> =
                throw PostImageConflictException("먼저 완료된 요청이 이미지를 연결했다")
            override fun findCreatedPostIdAfterValidationFailure(
                generationId: Long, actorStaffId: Long, idempotencyKey: String, requestFingerprint: String,
            ): Long? = 100L
        }
        then("완료된 같은 요청의 postId를 재생하고 새 작업을 만들지 않는다") {
            val command = createCommand().copy(
                contentMarkdown = "일반 텍스트 본문", imageKeys = listOf("image-key"))
            service(port, now).create(command) shouldBe 100L
            base.created shouldBe null
        }
    }

    given("서울 날짜 기준 과제 마감일") {
        val service = service(FakeAdminPostPort(), now)

        `when`("당일과 다음 날 D-day를 계산하면") {
            then("날짜 차이를 반환한다") {
                service.dDay(LocalDate.parse("2026-10-18")) shouldBe 0
                service.dDay(LocalDate.parse("2026-10-19")) shouldBe 1
            }
        }
    }

    given("다른 기수에서 발급한 목록 cursor") {
        val port = FakeAdminPostPort().apply {
            listRows = (1L..21L).map {
                AdminPostListItem(it, "공지 $it", PostCategoryCode.SESSION, now.minusSeconds(it), null, GroupAudience(AudienceGroup.ALL_USERS), 1, 0)
            }
        }
        val service = service(port, now)
        val cursor = service.findList(29, null, null).nextCursor

        `when`("다른 기수 조회에 재사용하면") {
            then("cursor를 거부한다") {
                shouldThrow<InvalidCursorException> { service.findList(30, null, cursor) }
            }
        }
    }

    given("새 공지 이미지 업로드 요청") {
        val service = service(FakeAdminPostPort(), now)

        `when`("PUT URL을 발급하면") {
            then("서명 유효 시간을 5분으로 제한한다") {
                val signed = service.presignImage(PresignPostImageCommand(
                    29, 1, "image.png", "image/png", 100,
                    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                ))
                Duration.between(Instant.EPOCH, signed.expiresAt) shouldBe Duration.ofMinutes(5)
            }
        }
    }

    given("삭제 대상 공지에 이미지가 있고 S3 정리가 실패하면") {
        val port = FakeAdminPostPort().apply {
            deletionJobs = listOf(PostImageDeletionJob("posts/29/key.png", now.plusSeconds(300)))
        }
        val storage = FakeStorage().apply { failPurge = true }
        val service = service(port, now, storage)

        `when`("관리자가 공지를 삭제하면") {
            service.delete(29, 100, 1)

            then("논리 삭제는 성공하고 이미지 정리 실패를 재시도 대상으로 기록한다") {
                storage.purged shouldBe listOf("posts/29/key.png" to false)
                port.failedKeys shouldBe listOf("posts/29/key.png")
            }
        }
    }

    given("S3가 응답하지 않는 삭제 대상 공지") {
        val port = FakeAdminPostPort().apply {
            deletionJobs = listOf(PostImageDeletionJob("posts/29/key.png", now.plusSeconds(300)))
        }
        val storage = FakeStorage().apply { blockPurge = true }
        val service = service(port, now, storage, Duration.ofMillis(200))

        `when`("관리자가 공지를 삭제하면") {
            val startedAt = System.nanoTime()
            service.delete(29, 100, 1)
            val elapsed = Duration.ofNanos(System.nanoTime() - startedAt)

            then("S3 정리를 시도하되 시간 예산 안에 응답하고 영속 재시도를 남긴다") {
                storage.purgeStarted.await(1, TimeUnit.SECONDS) shouldBe true
                (elapsed < Duration.ofSeconds(1)) shouldBe true
                port.failedKeys shouldBe listOf("posts/29/key.png")
            }
        }
    }
    given("본문과 독립적인 이미지 배열") {
        fun images(vararg keys: String) = keys.map { key ->
            StoredPostImage(key, 29, 1, "$key.png", "image/png", 1, "checksum", PostImageUploadStatus.PENDING)
        }
        then("본문 참조와 조회 결과 순서보다 요청 배열을 우선하고 일반 원문을 그대로 저장한다") {
            val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            port.images = images("first", "second")
            val text = "  ![두번째](post-image://second)\n![첫번째](post-image://first)  "
            service(port, now).create(createCommand().copy(contentMarkdown = text, imageKeys = listOf("first", "second")))
            port.created!!.post.contentMarkdown shouldBe text
            port.created!!.post.images.map { it.storageKey to it.displayOrder } shouldBe listOf("first" to 0, "second" to 1)
        }
        then("본문에 참조가 없어도 이미지를 연결하고 참조 문자열만 있으면 첨부하지 않는다") {
            val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            port.images = images("first")
            service(port, now).create(createCommand().copy(contentMarkdown = "참조 없음", imageKeys = listOf("first")))
            port.created!!.post.images.single().storageKey shouldBe "first"
            val textOnly = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            service(textOnly, now).create(createCommand().copy(contentMarkdown = "post-image://unknown"))
            textOnly.created!!.post.images shouldBe emptyList()
        }
        then("동일 배열은 멱등 재생하지만 같은 키로 배열 순서만 변경하면 충돌한다") {
            val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            port.images = images("first", "second")
            val service = service(port, now)
            val command = createCommand().copy(contentMarkdown = "일반 텍스트", imageKeys = listOf("first", "second"))
            service.create(command) shouldBe 100
            service.create(command) shouldBe 100
            shouldThrow<PostIdempotencyConflictException> { service.create(command.copy(imageKeys = command.imageKeys.reversed())) }
        }
        then("수정 시 기존 첨부의 재정렬과 신규 연결 및 해제 집합을 요청 순서로 계산한다") {
            val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            port.images = images("old", "keep", "new")
            val service = service(port, now)
            service.create(createCommand().copy(contentMarkdown = "원문", imageKeys = listOf("old", "keep")))
            port.existing = port.created!!.post.copy(id = backend.yappplus.post.PostId(100))
            port.images = port.images.map { if (it.imageKey == "keep") it.copy(status = PostImageUploadStatus.ATTACHED) else it }
            service.update(UpdateAdminPostCommand(29,100,1,"수정", "단순 텍스트",listOf("new","keep")))
            port.updated!!.post.images.map { it.storageKey to it.displayOrder } shouldBe listOf("new" to 0,"keep" to 1)
            port.updated!!.newlyAttachedImageKeys shouldBe setOf("new")
            port.updated!!.detachedImageKeys shouldBe setOf("old")
        }
        then("중복과 스물한 장은 저장 전에 거절한다") {
            listOf(listOf("same", "same"), (1..21).map { "image-$it" }).forEach { keys ->
                val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
                shouldThrow<IllegalArgumentException> { service(port, now).create(createCommand().copy(imageKeys = keys)) }
                port.created shouldBe null
            }
        }
        then("첨부 소유자와 기수 및 PENDING 상태 검증은 유지한다") {
            val variants = listOf(images("key").single().copy(ownerStaffId=2), images("key").single().copy(generationId=30),
                images("key").single().copy(status=PostImageUploadStatus.ATTACHED))
            variants.forEach { record ->
                val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
                port.images = listOf(record)
                shouldThrow<PostImageConflictException> { service(port, now).create(createCommand().copy(imageKeys=listOf("key"))) }
                port.created shouldBe null
            }
        }
        then("실제 metadata와 파일 signature 검증도 유지한다") {
            val port = FakeAdminPostPort(recipients = listOf(EligiblePostRecipient(7, "회원", 29, Position.PM)))
            port.images = listOf(images("key").single().copy(expectedSizeBytes=2))
            shouldThrow<InvalidPostImageException> { service(port, now).create(createCommand().copy(imageKeys=listOf("key"))) }
            port.images = images("key")
            shouldThrow<InvalidPostImageException> { service(port, now, FakeStorage().apply { invalidSignature=true }).create(createCommand().copy(imageKeys=listOf("key"))) }
            port.created shouldBe null
        }
    }

})

private fun service(
    port: AdminPostPort,
    now: Instant,
    storage: FakeStorage = FakeStorage(),
    immediatePurgeBudget: Duration = Duration.ofSeconds(2),
) = AdminPostService(
    port,
    storage,
    PostImageKeyGenerator { _, _ -> "posts/29/key.png" },
    Clock.fixed(now, ZoneOffset.UTC),
    immediatePurgeBudget = immediatePurgeBudget,
)

private fun createCommand() = CreateAdminPostCommand(
    generationId = 29,
    actorStaffId = 1,
    idempotencyKey = "request-1",
    categoryCode = PostCategoryCode.SESSION,
    audience = GroupAudience(AudienceGroup.ALL_USERS),
    title = "공지",
    contentMarkdown = "본문",
    imageKeys = emptyList(),
    assignmentDetails = null,
)

private class FakeStorage : PostImageStoragePort {
    var failPurge = false
    var blockPurge = false
    var invalidSignature = false
    val purgeStarted = CountDownLatch(1)
    val purged = mutableListOf<Pair<String, Boolean>>()
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration) =
        PresignedPostImageUpload(imageKey, "https://upload.example", Instant.EPOCH.plus(ttl), emptyMap())
    override fun inspect(imageKey: String) = InspectedPostImage("image/png", 1, "checksum")
    override fun readPrefix(imageKey: String, maximumBytes: Int) = if (invalidSignature) byteArrayOf() else byteArrayOf(0x89.toByte(),0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A)
    override fun presignGet(imageKey: String, ttl: Duration) = PresignedPostImageDownload("https://read.example", Instant.EPOCH.plus(ttl))
    override fun delete(imageKey: String) = Unit
    override fun purgeVersions(imageKey: String, removeMarkers: Boolean) {
        purgeStarted.countDown()
        purged += imageKey to removeMarkers
        if (blockPurge) Thread.sleep(5_000)
        if (failPurge) throw PostImageStorageException("S3 error")
    }
}

private class FakeAdminPostPort(
    private val recipients: List<EligiblePostRecipient> = emptyList(),
) : AdminPostPort {
    var created: PersistAdminPostCommand? = null
    var images: List<StoredPostImage> = emptyList()
    var existing: Post? = null
    var updated: PersistAdminPostUpdateCommand? = null
    var listRows: List<AdminPostListItem> = emptyList()
    var deletionJobs: List<PostImageDeletionJob> = emptyList()
    val failedKeys = mutableListOf<String>()
    override fun generationExists(generationId: Long) = true
    override fun findCreatedPostId(generationId: Long, actorStaffId: Long, idempotencyKey: String, requestFingerprint: String): Long? {
        val prior = created ?: return null
        if (prior.requestFingerprint != requestFingerprint) throw PostIdempotencyConflictException()
        return 100
    }
    override fun registerImage(image: StoredPostImage, expiresAt: Instant, cleanupAfter: Instant) = Unit
    override fun findImagesForUpdate(imageKeys: Set<String>) = images.filter { it.imageKey in imageKeys }.reversed()
    override fun findEligibleRecipients(generationId: Long, audience: backend.yappplus.post.PostAudience) = recipients
    override fun create(command: PersistAdminPostCommand): Long {
        if (recipients.isEmpty()) throw EmptyPostAudienceException()
        created = command
        return 100
    }
    override fun findPost(generationId: Long, postId: Long): Post? = existing
    override fun update(command: PersistAdminPostUpdateCommand) { updated = command }
    override fun deletePost(generationId: Long, postId: Long, actorStaffId: Long, deletedAt: Instant) = deletionJobs
    override fun claimPostImageDeletionJobs(now: Instant, limit: Int) = emptyList<PostImageDeletionJob>()
    override fun markPostImageDeletionChecked(imageKey: String, checkedAt: Instant, nextCheckAt: Instant) = Unit
    override fun markPostImageDeletionFailed(imageKey: String, failedAt: Instant) { failedKeys += imageKey }
    override fun countOverduePostImageDeletionJobs(now: Instant) = 0L
    override fun countFailedPostImageDeletionJobs() = failedKeys.size.toLong()
    override fun findPostList(generationId: Long, categoryCode: PostCategoryCode?, cursor: PostListCursor?, size: Int) = listRows
    override fun countPosts(generationId: Long, categoryCode: PostCategoryCode?) = listRows.size.toLong()
    override fun findPostDetail(generationId: Long, postId: Long): AdminPostDetail? = null
    override fun findRecipients(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int) = emptyList<AdminPostRecipient>()
    override fun countRecipients(generationId: Long, postId: Long, asOf: Instant) = 0L to 0L
    override fun claimImagesForCleanup(now: Instant, limit: Int) = emptyList<CleanupPostImage>()
    override fun markImageDeleted(imageKey: String, deletedAt: Instant) = Unit
    override fun releaseImageCleanupClaim(imageKey: String) = Unit
}
