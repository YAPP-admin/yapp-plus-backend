package backend.yappplus.session

import backend.yappplus.user.GenerationId
import java.net.URI
import java.math.BigDecimal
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
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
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
        require(
            (roadAddress == null && latitude == null && longitude == null && detailAddress == null) ||
                (roadAddress != null && latitude != null && longitude != null)
        ) { "Session location address and coordinates must be provided together." }
        if (roadAddress != null) {
            require(roadAddress.isNotBlank() && roadAddress.length <= MAX_ADDRESS_LENGTH) {
                "Session road address must be non-blank and $MAX_ADDRESS_LENGTH characters or fewer."
            }
        }
        if (detailAddress != null) {
            require(detailAddress.isNotBlank() && detailAddress.length <= MAX_ADDRESS_LENGTH) {
                "Session detail address must be non-blank and $MAX_ADDRESS_LENGTH characters or fewer."
            }
        }
        if (latitude != null) requireCoordinate(latitude, "latitude", "90")
        if (longitude != null) requireCoordinate(longitude, "longitude", "180")
    }

    private companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_URL_LENGTH = 2_048
        const val MAX_ADDRESS_LENGTH = 255

        fun requireCoordinate(value: BigDecimal, label: String, maximum: String) {
            require(value.abs() <= BigDecimal(maximum)) {
                "Session $label must be within ±$maximum."
            }
        }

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
