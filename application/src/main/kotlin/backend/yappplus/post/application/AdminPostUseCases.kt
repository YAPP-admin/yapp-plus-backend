package backend.yappplus.post.application

import backend.yappplus.post.AssignmentPostDetails
import backend.yappplus.post.Post
import backend.yappplus.post.PostAudience
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.PostImageMetadata
import backend.yappplus.staff.StaffId
import backend.yappplus.user.Position
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class PostImageUploadStatus { PENDING, UPLOADED_VERIFIED, ATTACHED, REJECTED, EXPIRED, DETACHED, DELETED }

data class PresignPostImageCommand(
    val generationId: Long,
    val actorStaffId: Long,
    val originalFilename: String,
    val contentType: String,
    val sizeBytes: Long,
    val checksumSha256: String,
)

data class PresignedPostImageUpload(
    val imageKey: String,
    val uploadUrl: String,
    val expiresAt: Instant,
    val requiredHeaders: Map<String, String>,
)

data class StoredPostImage(
    val imageKey: String,
    val generationId: Long,
    val ownerStaffId: Long,
    val originalFilename: String,
    val contentType: String,
    val expectedSizeBytes: Long,
    val expectedChecksumSha256: String,
    val status: PostImageUploadStatus,
)

data class InspectedPostImage(val contentType: String, val sizeBytes: Long, val checksumSha256: String)
data class PresignedPostImageDownload(val url: String, val expiresAt: Instant)
data class CleanupPostImage(val imageKey: String)
data class PostImageDeletionJob(val imageKey: String, val uploadExpiresAt: Instant)

interface PostImageStoragePort {
    fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): PresignedPostImageUpload
    fun inspect(imageKey: String): InspectedPostImage
    fun readPrefix(imageKey: String, maximumBytes: Int): ByteArray
    fun presignGet(imageKey: String, ttl: Duration): PresignedPostImageDownload
    fun delete(imageKey: String)
    fun purgeVersions(imageKey: String, removeMarkers: Boolean) = delete(imageKey)
}

fun interface PostImageKeyGenerator {
    fun generate(generationId: Long, originalFilename: String): String
}

data class CreateAdminPostCommand(
    val generationId: Long,
    val actorStaffId: Long,
    val idempotencyKey: String,
    val categoryCode: PostCategoryCode,
    val audience: PostAudience,
    val title: String,
    val contentMarkdown: String,
    val imageKeys: List<String>,
    val assignmentDetails: AssignmentPostDetails?,
)

data class UpdateAdminPostCommand(
    val generationId: Long,
    val postId: Long,
    val actorStaffId: Long,
    val title: String,
    val contentMarkdown: String,
    val imageKeys: List<String>,
)

data class EligiblePostRecipient(
    val userId: Long,
    val name: String,
    val generationNumber: Int?,
    val position: Position?,
)

data class PersistAdminPostCommand(
    val post: Post,
    val idempotencyKey: String,
    val requestFingerprint: String,
)

data class PersistAdminPostUpdateCommand(
    val post: Post,
    val newlyAttachedImageKeys: Set<String>,
    val detachedImageKeys: Set<String>,
    val cleanupAfter: Instant,
)

data class AdminPostListItem(
    val postId: Long,
    val title: String,
    val categoryCode: PostCategoryCode,
    val createdAt: Instant,
    val deadlineDate: LocalDate?,
    val audience: PostAudience,
    val recipientCount: Long,
    val readCount: Long,
)

data class AdminPostListSlice(
    val items: List<AdminPostListItem>,
    val totalPostCount: Long,
    val nextCursor: String?,
)

data class AdminPostDetail(
    val post: Post,
    val recipientCount: Long,
    val readCount: Long,
    val imageUrls: Map<String, String>,
)

data class AdminPostRecipient(
    val userId: Long,
    val name: String,
    val generationNumber: Int?,
    val position: Position?,
    val read: Boolean,
    val readAt: Instant?,
)

data class AdminPostRecipientSlice(
    val items: List<AdminPostRecipient>,
    val asOf: Instant,
    val recipientCount: Long,
    val readCount: Long,
    val nextCursor: String?,
)

data class AdminPostRecipientPage(val items: List<AdminPostRecipient>, val recipientCount: Long, val readCount: Long)

data class PostListCursor(val generationId: Long, val publishedAt: Instant, val postId: Long)
data class RecipientCursor(val generationId: Long, val postId: Long, val asOf: Instant, val readAt: Instant?, val userId: Long)

interface AdminPostPort {
    fun generationExists(generationId: Long): Boolean
    fun findCreatedPostId(generationId: Long, actorStaffId: Long, idempotencyKey: String, requestFingerprint: String): Long?
    fun findCreatedPostIdAfterValidationFailure(generationId: Long, actorStaffId: Long, idempotencyKey: String, requestFingerprint: String): Long? =
        findCreatedPostId(generationId, actorStaffId, idempotencyKey, requestFingerprint)
    fun registerImage(image: StoredPostImage, expiresAt: Instant, cleanupAfter: Instant)
    fun findImagesForUpdate(imageKeys: Set<String>): List<StoredPostImage>
    fun findEligibleRecipients(generationId: Long, audience: PostAudience): List<EligiblePostRecipient>
    fun create(command: PersistAdminPostCommand): Long
    fun findPost(generationId: Long, postId: Long): Post?
    fun update(command: PersistAdminPostUpdateCommand)
    fun deletePost(generationId: Long, postId: Long, actorStaffId: Long, deletedAt: Instant): List<PostImageDeletionJob>
    fun claimPostImageDeletionJobs(now: Instant, limit: Int): List<PostImageDeletionJob>
    fun markPostImageDeletionChecked(imageKey: String, checkedAt: Instant, nextCheckAt: Instant)
    fun markPostImageDeletionFailed(imageKey: String, failedAt: Instant)
    fun countOverduePostImageDeletionJobs(now: Instant): Long
    fun countFailedPostImageDeletionJobs(): Long
    fun findPostList(generationId: Long, categoryCode: PostCategoryCode?, cursor: PostListCursor?, size: Int): List<AdminPostListItem>
    fun countPosts(generationId: Long, categoryCode: PostCategoryCode?): Long
    fun findPostDetail(generationId: Long, postId: Long): AdminPostDetail?
    fun findRecipients(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int): List<AdminPostRecipient>
    fun countRecipients(generationId: Long, postId: Long, asOf: Instant): Pair<Long, Long>
    fun findRecipientPage(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int): AdminPostRecipientPage {
        val rows = findRecipients(generationId, postId, cursor, asOf, size)
        val counts = countRecipients(generationId, postId, asOf)
        return AdminPostRecipientPage(rows, counts.first, counts.second)
    }
    fun claimImagesForCleanup(now: Instant, limit: Int): List<CleanupPostImage>
    fun markImageDeleted(imageKey: String, deletedAt: Instant)
    fun releaseImageCleanupClaim(imageKey: String)
}

class AdminPostService(
    private val port: AdminPostPort,
    private val storage: PostImageStoragePort,
    private val imageKeyGenerator: PostImageKeyGenerator,
    private val clock: Clock,
    private val uploadTtl: Duration = Duration.ofMinutes(5),
    private val downloadTtl: Duration = Duration.ofMinutes(5),
    private val cleanupDelay: Duration = Duration.ofDays(7),
    private val immediatePurgeBudget: Duration = Duration.ofSeconds(2),
) {
    private val immediatePurgeExecutor = Executors.newVirtualThreadPerTaskExecutor()
    fun presignImage(command: PresignPostImageCommand): PresignedPostImageUpload {
        require(command.generationId > 0 && command.actorStaffId > 0) { "Invalid generation or actor." }
        requireGeneration(command.generationId)
        validateImageInput(command.originalFilename, command.contentType, command.sizeBytes, command.checksumSha256)
        val now = clock.instant()
        val imageKey = imageKeyGenerator.generate(command.generationId, command.originalFilename)
        val presigned = storage.presignPut(imageKey, command.contentType, command.checksumSha256, uploadTtl)
        port.registerImage(
            StoredPostImage(
                imageKey,
                command.generationId,
                command.actorStaffId,
                command.originalFilename,
                command.contentType,
                command.sizeBytes,
                command.checksumSha256,
                PostImageUploadStatus.PENDING,
            ),
            now.plus(uploadTtl),
            now.plus(cleanupDelay),
        )
        return presigned
    }

    fun create(command: CreateAdminPostCommand): Long {
        requireGeneration(command.generationId)
        require(command.idempotencyKey.isNotBlank() && command.idempotencyKey.length <= 100) { "A valid Idempotency-Key is required." }
        val requestFingerprint = fingerprint(command)
        port.findCreatedPostId(command.generationId, command.actorStaffId, command.idempotencyKey, requestFingerprint)?.let { return it }
        val now = clock.instant()
        val images = try {
            verifyImages(command.generationId, command.actorStaffId, orderedImageKeys(command.contentMarkdown, command.imageKeys))
        } catch (validationFailure: RuntimeException) {
            port.findCreatedPostIdAfterValidationFailure(command.generationId, command.actorStaffId, command.idempotencyKey, requestFingerprint)
                ?.let { return it }
            throw validationFailure
        }
        val post = Post(
            generationId = backend.yappplus.user.GenerationId(command.generationId),
            authorStaffId = StaffId(command.actorStaffId),
            categoryCode = command.categoryCode,
            audience = command.audience,
            title = command.title,
            contentMarkdown = command.contentMarkdown,
            createdAt = now,
            publishedAt = now,
            assignmentDetails = command.assignmentDetails,
            images = images,
        )
        return port.create(PersistAdminPostCommand(post, command.idempotencyKey, requestFingerprint))
    }

    fun update(command: UpdateAdminPostCommand) {
        requireGeneration(command.generationId)
        val existing = port.findPost(command.generationId, command.postId) ?: throw AdminPostNotFoundException(command.postId)
        require(existing.authorStaffId.value > 0 && command.actorStaffId > 0) { "Invalid actor." }
        val verified = verifyImages(
            command.generationId,
            command.actorStaffId,
            orderedImageKeys(command.contentMarkdown, command.imageKeys),
            existing.images.map { it.storageKey }.toSet(),
        )
        val updated = existing.update(command.title, command.contentMarkdown, verified, clock.instant())
        val old = existing.images.map { it.storageKey }.toSet()
        val new = verified.map { it.storageKey }.toSet()
        port.update(PersistAdminPostUpdateCommand(updated, new - old, old - new, clock.instant().plus(cleanupDelay)))
    }

    fun delete(generationId: Long, postId: Long, actorStaffId: Long) {
        requireGeneration(generationId)
        require(postId > 0 && actorStaffId > 0) { "Invalid post or actor." }
        val now = clock.instant()
        val jobs = port.deletePost(generationId, postId, actorStaffId, now)
        val deadline = System.nanoTime() + immediatePurgeBudget.toNanos()
        val attempts = jobs.map { job ->
            job to immediatePurgeExecutor.submit(Callable { storage.purgeVersions(job.imageKey, now >= job.uploadExpiresAt) })
        }
        attempts.forEach { (job, attempt) ->
            val remaining = deadline - System.nanoTime()
            val succeeded = remaining > 0 && runCatching { attempt.get(remaining, TimeUnit.NANOSECONDS) }.isSuccess
            if (succeeded) {
                port.markPostImageDeletionChecked(job.imageKey, now, nextImageCheck(now, job.uploadExpiresAt))
            } else {
                attempt.cancel(true)
                port.markPostImageDeletionFailed(job.imageKey, now)
            }
        }
    }

    fun cleanupDeletedPostImages(limit: Int = 100): Int {
        val now = clock.instant()
        val jobs = port.claimPostImageDeletionJobs(now, limit)
        jobs.forEach { job ->
            runCatching { storage.purgeVersions(job.imageKey, now >= job.uploadExpiresAt) }
                .onSuccess { port.markPostImageDeletionChecked(job.imageKey, now, nextImageCheck(now, job.uploadExpiresAt)) }
                .onFailure { port.markPostImageDeletionFailed(job.imageKey, now) }
        }
        return jobs.size
    }

    fun overdueDeletedPostImageCount(): Long = port.countOverduePostImageDeletionJobs(clock.instant())
    fun failedDeletedPostImageCount(): Long = port.countFailedPostImageDeletionJobs()

    private fun nextImageCheck(now: Instant, uploadExpiresAt: Instant): Instant =
        if (now < uploadExpiresAt) uploadExpiresAt.plusSeconds(1) else now.plus(Duration.ofDays(1))

    fun findList(generationId: Long, categoryCode: PostCategoryCode?, cursor: String?, size: Int = 20): AdminPostListSlice {
        requireGeneration(generationId)
        require(size in 1..100) { "size must be between 1 and 100." }
        val decoded = cursor?.let(::decodePostCursor)
        if (decoded != null && decoded.generationId != generationId) throw InvalidCursorException()
        val rows = port.findPostList(generationId, categoryCode, decoded, size + 1)
        val page = rows.take(size)
        return AdminPostListSlice(
            page,
            port.countPosts(generationId, categoryCode),
            rows.getOrNull(size - 1)?.takeIf { rows.size > size }?.let { encodePostCursor(PostListCursor(generationId, it.createdAt, it.postId)) },
        )
    }

    fun findDetail(generationId: Long, postId: Long): AdminPostDetail {
        requireGeneration(generationId)
        val detail = port.findPostDetail(generationId, postId) ?: throw AdminPostNotFoundException(postId)
        val urls = detail.post.images.associate { image ->
            image.storageKey to storage.presignGet(image.storageKey, downloadTtl).url
        }
        return detail.copy(imageUrls = urls)
    }

    fun findRecipients(generationId: Long, postId: Long, cursor: String?, size: Int = 20): AdminPostRecipientSlice {
        requireGeneration(generationId)
        require(size in 1..100) { "size must be between 1 and 100." }
        val decoded = cursor?.let(::decodeRecipientCursor)
        if (decoded != null && (decoded.generationId != generationId || decoded.postId != postId)) throw InvalidCursorException()
        val asOf = decoded?.asOf ?: clock.instant()
        val result = port.findRecipientPage(generationId, postId, decoded, asOf, size + 1)
        val rows = result.items
        val page = rows.take(size)
        val next = if (rows.size > size && page.isNotEmpty()) {
            val last = page.last()
            encodeRecipientCursor(RecipientCursor(generationId, postId, asOf, last.readAt, last.userId))
        } else null
        return AdminPostRecipientSlice(page, asOf, result.recipientCount, result.readCount, next)
    }

    fun dDay(deadlineDate: LocalDate): Long = ChronoUnit.DAYS.between(LocalDate.now(clock.withZone(SEOUL)), deadlineDate)

    fun cleanupImages(limit: Int = 100): Int {
        val now = clock.instant()
        val claimed = port.claimImagesForCleanup(now, limit)
        claimed.forEach { image ->
            runCatching { storage.delete(image.imageKey) }
                .onSuccess { port.markImageDeleted(image.imageKey, now) }
                .onFailure { port.releaseImageCleanupClaim(image.imageKey) }
        }
        return claimed.size
    }

    private fun requireGeneration(generationId: Long) {
        require(generationId > 0) { "generationId must be positive." }
        if (!port.generationExists(generationId)) throw PostGenerationNotFoundException(generationId)
    }

    private fun verifyImages(generationId: Long, actorStaffId: Long, keys: List<String>, alreadyAttached: Set<String> = emptySet()): List<PostImageMetadata> {
        require(keys.size <= 20 && keys.distinct().size == keys.size) { "Image keys must be unique and contain at most 20 entries." }
        if (keys.isEmpty()) return emptyList()
        val records = port.findImagesForUpdate(keys.toSet()).associateBy { it.imageKey }
        return keys.mapIndexed { index, key ->
            val record = records[key] ?: throw InvalidPostImageException("Unknown image key: $key")
            if (record.generationId != generationId || (record.ownerStaffId != actorStaffId && key !in alreadyAttached)) {
                throw PostImageConflictException("The image does not belong to this request context.")
            }
            if (key !in alreadyAttached && record.status != PostImageUploadStatus.PENDING) {
                throw PostImageConflictException("The image is not pending attachment.")
            }
            val inspected = try {
                storage.inspect(key)
            } catch (exception: RuntimeException) {
                throw PostImageStorageException("이미지 저장 확인에 실패했습니다.", exception)
            }
            if (inspected.contentType != record.contentType || inspected.sizeBytes != record.expectedSizeBytes || inspected.checksumSha256 != record.expectedChecksumSha256) {
                throw InvalidPostImageException("Uploaded image metadata does not match the presigned request.")
            }
            validateMagicBytes(record.contentType, storage.readPrefix(key, 12))
            PostImageMetadata(key, record.originalFilename, inspected.contentType, inspected.sizeBytes, index)
        }
    }

    private fun orderedImageKeys(contentMarkdown: String, suppliedKeys: List<String>): List<String> {
        require(suppliedKeys.size <= 20 && suppliedKeys.distinct().size == suppliedKeys.size) {
            "Image keys must be unique and contain at most 20 entries."
        }
        val firstAppearance = IMAGE_REFERENCE.findAll(contentMarkdown).map { it.groupValues[1] }.distinct().toList()
        require(firstAppearance.toSet() == suppliedKeys.toSet()) { "Markdown image references and imageKeys must match." }
        return firstAppearance
    }

    private fun validateImageInput(filename: String, contentType: String, sizeBytes: Long, checksum: String) {
        PostImageMetadata("validation", filename, contentType, sizeBytes, 0)
        require(BASE64_SHA256.matches(checksum)) { "checksumSha256 must be a base64 encoded SHA-256 checksum." }
    }

    private fun validateMagicBytes(contentType: String, bytes: ByteArray) {
        val valid = when (contentType) {
            "image/jpeg" -> bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            "image/png" -> bytes.size >= PNG_SIGNATURE.size && bytes.take(PNG_SIGNATURE.size).toByteArray().contentEquals(PNG_SIGNATURE)
            else -> false
        }
        if (!valid) throw InvalidPostImageException("Uploaded object is not a valid JPEG or PNG image.")
    }

    private fun decodePostCursor(value: String): PostListCursor = decode(value).split('|').let { parts ->
        if (parts.size != 3) throw InvalidCursorException()
        runCatching { PostListCursor(parts[0].toLong(), Instant.parse(parts[1]), parts[2].toLong()) }.getOrElse { throw InvalidCursorException() }
    }

    private fun encodePostCursor(cursor: PostListCursor) = encode("${cursor.generationId}|${cursor.publishedAt}|${cursor.postId}")

    private fun decodeRecipientCursor(value: String): RecipientCursor = decode(value).split('|').let { parts ->
        if (parts.size != 5) throw InvalidCursorException()
        runCatching { RecipientCursor(parts[0].toLong(), parts[1].toLong(), Instant.parse(parts[2]), parts[3].takeIf(String::isNotEmpty)?.let(Instant::parse), parts[4].toLong()) }
            .getOrElse { throw InvalidCursorException() }
    }

    private fun encodeRecipientCursor(cursor: RecipientCursor) = encode("${cursor.generationId}|${cursor.postId}|${cursor.asOf}|${cursor.readAt ?: ""}|${cursor.userId}")
    private fun encode(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
    private fun decode(value: String) = runCatching { String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8) }.getOrElse { throw InvalidCursorException() }

    private fun fingerprint(command: CreateAdminPostCommand): String {
        val audience = when (val value = command.audience) {
            is backend.yappplus.post.GroupAudience -> "GROUP:${value.target.name}"
            is backend.yappplus.post.AssignmentAudience -> "POSITIONS:${value.positions.map(Position::name).sorted().joinToString(",") }"
        }
        val assignment = command.assignmentDetails?.let {
            "${it.deadlineDate}|${it.submissionUrl}|${it.submissionLinkText}"
        }.orEmpty()
        val canonical = listOf(
            command.generationId,
            command.actorStaffId,
            command.categoryCode.value,
            audience,
            command.title,
            command.contentMarkdown,
            orderedImageKeys(command.contentMarkdown, command.imageKeys).joinToString(","),
            assignment,
        ).joinToString("\u001F")
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
        val BASE64_SHA256 = Regex("^[A-Za-z0-9+/]{43}=$")
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val IMAGE_REFERENCE = Regex("post-image://([A-Za-z0-9._/-]+)")
    }
}

class AdminPostNotFoundException(postId: Long) : RuntimeException("Post was not found: $postId")
class PostGenerationNotFoundException(generationId: Long) : RuntimeException("Generation was not found: $generationId")
class InvalidPostImageException(message: String) : RuntimeException(message)
class PostImageConflictException(message: String) : RuntimeException(message)
class PostImageStorageException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class PostIdempotencyConflictException : RuntimeException("The Idempotency-Key was already used with a different request.")
class InvalidCursorException : RuntimeException("The cursor is invalid.")
class EmptyPostAudienceException : RuntimeException("The post audience is empty.")
