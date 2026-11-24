package backend.yappplus.user

enum class MemberRejectionReasonViolation { EMPTY, TOO_LONG, CONTROL_CHARACTER, INVALID_UNICODE }

class InvalidMemberRejectionReasonException(val violation: MemberRejectionReasonViolation) :
    RuntimeException("Invalid member rejection reason: ${violation.name}")

/** A normalized reason shared by account review and membership application review. */
class MemberRejectionReason private constructor(val value: String) {
    companion object {
        const val MAX_CODE_POINTS = 2_000

        fun of(raw: String): MemberRejectionReason {
            // Reject unpaired surrogates before JDBC could replace them during UTF-8 encoding.
            var index = 0
            while (index < raw.length) {
                val char = raw[index]
                when {
                    Character.isHighSurrogate(char) -> {
                        if (index + 1 >= raw.length || !Character.isLowSurrogate(raw[index + 1])) invalid(MemberRejectionReasonViolation.INVALID_UNICODE)
                        index += 2
                    }
                    Character.isLowSurrogate(char) -> invalid(MemberRejectionReasonViolation.INVALID_UNICODE)
                    else -> index++
                }
            }
            val newlines = raw.replace("\r\n", "\n").replace('\r', '\n')
            // Some forbidden controls are whitespace: trim must not silently hide them.
            if (newlines.any { Character.isISOControl(it) && it != '\n' && it != '\t' }) {
                invalid(MemberRejectionReasonViolation.CONTROL_CHARACTER)
            }
            val normalized = newlines.trim()
            if (normalized.isEmpty()) invalid(MemberRejectionReasonViolation.EMPTY)
            if (normalized.codePointCount(0, normalized.length) > MAX_CODE_POINTS) invalid(MemberRejectionReasonViolation.TOO_LONG)
            return MemberRejectionReason(normalized)
        }

        private fun invalid(violation: MemberRejectionReasonViolation): Nothing =
            throw InvalidMemberRejectionReasonException(violation)
    }
}
