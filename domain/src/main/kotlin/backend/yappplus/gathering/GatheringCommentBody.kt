package backend.yappplus.gathering

import java.util.regex.Pattern

@JvmInline
value class GatheringCommentBody(val value: String) {
    init {
        if (value.isBlank() || '\u0000' in value || OVER_LIMIT.matcher(value).lookingAt()) {
            throw InvalidGatheringCommentBodyException()
        }
    }

    companion object {
        const val MAX_LENGTH = 200
        private val OVER_LIMIT = Pattern.compile("\\X{${MAX_LENGTH + 1}}")
    }
}

class InvalidGatheringCommentBodyException :
    RuntimeException("Comment body must contain text and be at most ${GatheringCommentBody.MAX_LENGTH} characters.")
