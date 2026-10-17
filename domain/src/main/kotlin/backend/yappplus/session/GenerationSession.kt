package backend.yappplus.session

import backend.yappplus.user.GenerationId
import java.net.URI
import java.time.Instant

@JvmInline
value class SessionId(val value: Long) {
    init {
        require(value > 0) { "Session id must be positive." }
    }
}

enum class SessionType {
    REGULAR,
    TEAM,
}

data class SessionLocation(
    val name: String,
    val url: String? = null,
) {
    init {
        require(name.isNotBlank()) { "Session location name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) {
            "Session location name must be $MAX_NAME_LENGTH characters or fewer."
        }
        if (url != null) {
            require(url.length <= MAX_URL_LENGTH) { "Session location URL must be $MAX_URL_LENGTH characters or fewer." }
            requireUrl(url)
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_URL_LENGTH = 2_048

        fun requireUrl(value: String) {
            val uri = runCatching { URI(value) }.getOrNull()
            require(uri != null && uri.isAbsolute && uri.scheme in setOf("http", "https")) {
                "Session location URL must be an absolute HTTP(S) URL."
            }
        }
    }
}

data class GenerationSession(
    val id: SessionId? = null,
    val generationId: GenerationId,
    val name: String,
    val type: SessionType,
    val startsAt: Instant,
    val endsAt: Instant,
    val location: SessionLocation?,
    val attendanceClosedAt: Instant? = null,
) {
    init {
        require(name.isNotBlank()) { "Session name must not be blank." }
        require(name.length <= MAX_NAME_LENGTH) { "Session name must be $MAX_NAME_LENGTH characters or fewer." }
        require(endsAt > startsAt) { "Session end time must be after its start time." }
        require((type == SessionType.REGULAR) == (location != null)) {
            "Regular sessions require a location and team sessions must not have one."
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 100
    }
}
