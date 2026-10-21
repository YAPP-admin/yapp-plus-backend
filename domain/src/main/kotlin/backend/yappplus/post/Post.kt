package backend.yappplus.post

import backend.yappplus.user.GenerationId
import backend.yappplus.staff.StaffId
import java.net.URI
import java.time.Instant
import java.time.LocalDate

@JvmInline
value class PostId(val value: Long) {
    init {
        require(value > 0) { "Post id must be positive." }
    }
}

@JvmInline
value class PostCategoryCode(val value: String) {
    init {
        require(CODE_PATTERN.matches(value)) {
            "Post category code must contain only uppercase letters, numbers, and underscores."
        }
        require(value.length <= MAX_LENGTH) { "Post category code must be $MAX_LENGTH characters or fewer." }
    }

    companion object {
        private const val MAX_LENGTH = 50
        private val CODE_PATTERN = Regex("^[A-Z][A-Z0-9_]*$")

        val SESSION = PostCategoryCode("SESSION")
        val ASSIGNMENT = PostCategoryCode("ASSIGNMENT")
        val OPERATION = PostCategoryCode("OPERATION")
        /** Legacy database value. New posts must use [OPERATION]. */
        val OTHER = PostCategoryCode("OTHER")
    }
}

data class AssignmentPostDetails(
    val deadlineDate: LocalDate,
    val submissionUrl: String,
    val submissionLinkText: String,
) {
    init {
        require(submissionUrl.length <= MAX_URL_LENGTH) {
            "Assignment submission URL must be $MAX_URL_LENGTH characters or fewer."
        }
        requireHttpUrl(submissionUrl, "Assignment submission URL")
        require(submissionLinkText.isNotBlank()) { "Assignment submission link text must not be blank." }
        require(submissionLinkText.length <= MAX_LINK_TEXT_LENGTH) {
            "Assignment submission link text must be $MAX_LINK_TEXT_LENGTH characters or fewer."
        }
    }

    private companion object {
        const val MAX_URL_LENGTH = 2_048
        const val MAX_LINK_TEXT_LENGTH = 200
    }
}

data class PostImageMetadata(
    val storageKey: String,
    val originalFilename: String,
    val contentType: String,
    val sizeBytes: Long,
    val displayOrder: Int,
) {
    init {
        require(storageKey.isNotBlank()) { "Post image storage key must not be blank." }
        require(storageKey.length <= MAX_STORAGE_KEY_LENGTH) {
            "Post image storage key must be $MAX_STORAGE_KEY_LENGTH characters or fewer."
        }
        require(originalFilename.isNotBlank()) { "Post image filename must not be blank." }
        require(originalFilename.length <= MAX_FILENAME_LENGTH) {
            "Post image filename must be $MAX_FILENAME_LENGTH characters or fewer."
        }
        require(contentType in ALLOWED_CONTENT_TYPES) { "Post image must be JPEG or PNG." }
        require(sizeBytes in 1..MAX_SIZE_BYTES) { "Post image must be 10 MB or smaller." }
        require(displayOrder >= 0) { "Post image display order must not be negative." }
    }

    private companion object {
        val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/png")
        const val MAX_STORAGE_KEY_LENGTH = 1_024
        const val MAX_FILENAME_LENGTH = 255
        const val MAX_SIZE_BYTES = 10L * 1024 * 1024
    }
}

data class Post(
    val id: PostId? = null,
    val generationId: GenerationId,
    val authorStaffId: StaffId,
    val categoryCode: PostCategoryCode,
    val audience: PostAudience,
    val title: String,
    val contentMarkdown: String,
    val createdAt: Instant,
    val publishedAt: Instant,
    val updatedAt: Instant = createdAt,
    val assignmentDetails: AssignmentPostDetails? = null,
    val images: List<PostImageMetadata> = emptyList(),
) {
    init {
        validateText(title, contentMarkdown)
        require(createdAt == publishedAt) { "A post must be published immediately when it is created." }
        require(updatedAt >= createdAt) { "Post update time must not be before its creation time." }
        when (categoryCode) {
            PostCategoryCode.ASSIGNMENT -> {
                require(audience is AssignmentAudience) { "Assignment posts must target positions." }
                require(assignmentDetails != null) { "Assignment posts must have assignment details." }
            }
            PostCategoryCode.SESSION, PostCategoryCode.OPERATION -> {
                require(audience is GroupAudience) { "Non-assignment posts must target one group." }
                require(assignmentDetails == null) { "Only assignment posts may have assignment details." }
            }
            else -> throw IllegalArgumentException("Unsupported post category: ${categoryCode.value}")
        }
        validateImages(contentMarkdown, images)
    }

    fun update(
        title: String,
        contentMarkdown: String,
        images: List<PostImageMetadata>,
        updatedAt: Instant,
    ): Post {
        validateText(title, contentMarkdown)
        require(updatedAt >= this.updatedAt) { "Post updates must be chronological." }
        validateImages(contentMarkdown, images)
        return copy(title = title, contentMarkdown = contentMarkdown, images = images, updatedAt = updatedAt)
    }

    private fun validateText(title: String, contentMarkdown: String) {
        require(title.isNotBlank()) { "Post title must not be blank." }
        require(title.length <= MAX_TITLE_LENGTH) { "Post title must be $MAX_TITLE_LENGTH characters or fewer." }
        require(contentMarkdown.isNotBlank()) { "Post content must not be blank." }
    }

    private fun validateImages(contentMarkdown: String, images: List<PostImageMetadata>) {
        require(images.size <= MAX_IMAGE_COUNT) { "A post may contain at most $MAX_IMAGE_COUNT images." }
        require(images.map { it.displayOrder }.distinct().size == images.size) {
            "Post image display orders must not be duplicated."
        }
        require(images.map { it.storageKey }.distinct().size == images.size) {
            "Post image storage keys must not be duplicated."
        }
        val referencedKeys = IMAGE_REFERENCE.findAll(contentMarkdown).map { it.groupValues[1] }.toSet()
        require(referencedKeys == images.map { it.storageKey }.toSet()) {
            "Markdown image references and post images must match."
        }
    }

    private companion object {
        const val MAX_TITLE_LENGTH = 200
        const val MAX_IMAGE_COUNT = 20
        val IMAGE_REFERENCE = Regex("post-image://([A-Za-z0-9._/-]+)")
    }
}

private fun requireHttpUrl(value: String, fieldName: String) {
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && uri.isAbsolute && uri.scheme in setOf("http", "https")) {
        "$fieldName must be an absolute HTTP(S) URL."
    }
}
