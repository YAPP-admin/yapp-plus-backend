package backend.yappplus.post

import com.fasterxml.jackson.annotation.JsonCreator
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.JsonNode

/** 전체 선택은 HTTP 요청에서만 사용하며 회원의 실제 직군에는 저장하지 않는다. */
@Schema(description = "과제 공지 대상 직군. ALL은 현재 지원하는 전체 직군으로 정규화한다.")
enum class PostAudiencePosition {
    ALL, PM, DESIGN, ANDROID, IOS, WEB, MOBILE, SERVER, AI_NATIVE;

    companion object {
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun fromJson(value: JsonNode): PostAudiencePosition {
            require(value.isString) { "positions must contain string enum values." }
            return valueOf(value.stringValue())
        }
    }
}
