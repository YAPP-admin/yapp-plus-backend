package backend.yappplus.post

import backend.yappplus.user.CohortId
import backend.yappplus.user.MembershipId
import java.net.URI
import java.time.Instant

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
        val OTHER = PostCategoryCode("OTHER")
    }
}

data class AssignmentPostDetails(
    val deadlineAt: Instant,
    val submissionUrl: String,
    val submissionAudienceSetId: AudienceSetId,
) {
    init {
        require(submissionUrl.length <= MAX_URL_LENGTH) {
            "Assignment submission URL must be $MAX_URL_LENGTH characters or fewer."
        }
        requireHttpUrl(submissionUrl, "Assignment submission URL")
    }

    private companion object {
        const val MAX_URL_LENGTH = 2_048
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
    val cohortId: CohortId,
    val authorMembershipId: MembershipId,
    val visibilityAudienceSetId: AudienceSetId,
    val categoryCode: PostCategoryCode,
    val title: String,
    val contentMarkdown: String,
    val publishedAt: Instant,
    val assignmentDetails: AssignmentPostDetails? = null,
    val images: List<PostImageMetadata> = emptyList(),
) {
    init {
        require(title.isNotBlank()) { "Post title must not be blank." }
        require(title.length <= MAX_TITLE_LENGTH) { "Post title must be $MAX_TITLE_LENGTH characters or fewer." }
        require(contentMarkdown.isNotBlank()) { "Post content must not be blank." }
        require((categoryCode == PostCategoryCode.ASSIGNMENT) == (assignmentDetails != null)) {
            "Only assignment posts must have assignment details."
        }
        require(images.map { it.displayOrder }.distinct().size == images.size) {
            "Post image display orders must not be duplicated."
        }
        require(images.map { it.storageKey }.distinct().size == images.size) {
            "Post image storage keys must not be duplicated."
        }
    }

    private companion object {
        const val MAX_TITLE_LENGTH = 200
    }
}

private fun requireHttpUrl(value: String, fieldName: String) {
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && uri.isAbsolute && uri.scheme in setOf("http", "https")) {
        "$fieldName must be an absolute HTTP(S) URL."
    }
}
