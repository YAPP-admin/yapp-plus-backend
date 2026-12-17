package backend.yappplus.gathering

import java.util.Collections
import java.util.regex.Pattern

/** COM-03 requires a photo and allows an optional body. YAP-193 caps the photos at ten. */
class GatheringPostContent(
    val body: String?,
    photoReferences: List<String>,
) {
    val photoReferences: List<String> = Collections.unmodifiableList(photoReferences.toList())
    val representativePhotoReference: String get() = photoReferences.first()

    init {
        require(this.photoReferences.size in 1..MAX_PHOTOS) {
            "Gathering posts must have between 1 and $MAX_PHOTOS photos."
        }
        require(this.photoReferences.all { it.isNotBlank() }) { "Gathering photo references must not be blank." }
        require(body == null || !BODY_OVER_LIMIT.matcher(body).lookingAt()) {
            "Gathering post body must be $MAX_BODY_LENGTH characters or fewer."
        }
    }

    private companion object {
        const val MAX_PHOTOS = 10
        const val MAX_BODY_LENGTH = 500
        val BODY_OVER_LIMIT: Pattern = Pattern.compile("\\X{${MAX_BODY_LENGTH + 1}}")
    }
}
