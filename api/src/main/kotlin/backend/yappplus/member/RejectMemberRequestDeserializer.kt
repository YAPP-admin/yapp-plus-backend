package backend.yappplus.member

import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer

internal enum class RejectMemberRequestError(val message: String) {
    MISSING("반려 사유를 입력해 주세요."),
    WRONG_TYPE("반려 사유는 문자열로 입력해 주세요."),
    MALFORMED("요청 형식을 확인해 주세요."),
}

internal class InvalidRejectMemberRequestException(val error: RejectMemberRequestError) : IllegalArgumentException(error.message)

/** Scoped to this request: never enable string coercion or change other APIs' JSON behavior. */
internal class RejectMemberRequestDeserializer : ValueDeserializer<RejectMemberRequest>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext): RejectMemberRequest {
        val node = context.readTree(parser)
        if (!node.isObject || parser.nextToken() != null) {
            throw InvalidRejectMemberRequestException(RejectMemberRequestError.MALFORMED)
        }
        val reason = node.get("reason")
        if (reason == null || reason.isNull) throw InvalidRejectMemberRequestException(RejectMemberRequestError.MISSING)
        if (!reason.isString) throw InvalidRejectMemberRequestException(RejectMemberRequestError.WRONG_TYPE)
        return RejectMemberRequest(reason.stringValue())
    }
}
