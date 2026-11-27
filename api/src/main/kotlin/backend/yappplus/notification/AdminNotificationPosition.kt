package backend.yappplus.notification

import backend.yappplus.user.Position
import com.fasterxml.jackson.annotation.JsonCreator
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.JsonNode

/** ALL is an API filter value, not a membership's actual Position. */
@Schema(description = "ALL은 전체 직군이며 나머지 값은 개별 직군이다.")
enum class AdminNotificationPosition {
    ALL, PM, DESIGN, ANDROID, IOS, MOBILE, WEB, SERVER, AI_NATIVE;

    fun toDomain(): Position? = if (this == ALL) null else Position.valueOf(name)

    companion object {
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun fromJson(value: JsonNode): AdminNotificationPosition {
            require(value.isString) { "position must be a string enum." }
            return valueOf(value.stringValue())
        }
    }
}
