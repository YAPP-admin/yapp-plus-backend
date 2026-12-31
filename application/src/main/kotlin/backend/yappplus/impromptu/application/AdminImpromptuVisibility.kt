package backend.yappplus.impromptu.application

interface AdminImpromptuVisibilityPort {
    fun setHiddenReason(id: Long, reason: String?)
}

class InvalidImpromptuHideReasonException : RuntimeException("Hide reason must contain 1 to 300 characters.")

class AdminImpromptuVisibility(private val persistence: AdminImpromptuVisibilityPort) {
    fun hide(id: Long, reason: String) {
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > 300 || '\u0000' in trimmed) {
            throw InvalidImpromptuHideReasonException()
        }
        persistence.setHiddenReason(id, trimmed)
    }

    fun unhide(id: Long) = persistence.setHiddenReason(id, null)
}
