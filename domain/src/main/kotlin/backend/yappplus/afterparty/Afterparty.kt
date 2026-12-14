package backend.yappplus.afterparty

import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant

enum class AfterpartyInvitationRole { PLAYER, OB, COMPLETED_MEMBER, DEFERRED, STAFF }
enum class AfterpartyState { OPEN, CLOSED, ENDED }
enum class AfterpartyResponse { UNANSWERED, ATTENDING, NOT_ATTENDING }
enum class AfterpartyGroupKind { TEAM, STAFF, UNASSIGNED }

/** Immutable schedule and text rules, independent of HTTP and persistence. */
data class AfterpartyDefinition(
    val title: String,
    val content: String,
    val startsAt: Instant,
    val deadline: Instant,
    val invitationRoles: Set<AfterpartyInvitationRole>,
    val hyperlink: String? = null,
) {
    init {
        require(title == title.trim() && title.isNotBlank()) { "Title must be trimmed and non-blank." }
        require(content == content.trim() && content.isNotBlank()) { "Content must be trimmed and non-blank." }
        require(title.codePointCount(0, title.length) in 1..50) { "Title must contain 1 to 50 characters." }
        require(content.codePointCount(0, content.length) in 1..2000) { "Content must contain 1 to 2000 characters." }
        require(StandardCharsets.UTF_8.newEncoder().canEncode(title) && StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            "Text must be valid Unicode."
        }
        require(title.none { Character.isISOControl(it) || it == '\u2028' || it == '\u2029' }) { "Title must be one line." }
        require('\u0000' !in content) { "Content contains NUL." }
        hyperlink?.let {
            require(it.length <= 2_048) { "Hyperlink must be 2048 characters or fewer." }
            val uri = runCatching { URI(it) }.getOrNull()
            require(uri?.host != null && uri.scheme.lowercase() in setOf("http", "https")) {
                "Hyperlink must be an absolute HTTP(S) URL with a host."
            }
            require(StandardCharsets.UTF_8.newEncoder().canEncode(it)) { "Hyperlink must be valid Unicode." }
        }
        require(deadline < startsAt) { "Deadline must be before the start." }
        require(invitationRoles.isNotEmpty()) { "At least one invitation role is required." }
    }

    fun requireFuture(now: Instant) {
        require(now < deadline) { "Deadline and start must be in the future." }
    }

    fun stateAt(now: Instant): AfterpartyState = when {
        now >= startsAt -> AfterpartyState.ENDED
        now >= deadline -> AfterpartyState.CLOSED
        else -> AfterpartyState.OPEN
    }
}
