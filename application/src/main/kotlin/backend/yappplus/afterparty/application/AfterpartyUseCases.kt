package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.*
import backend.yappplus.user.Position
import java.time.Instant

class AfterpartyNotFoundException : RuntimeException("Afterparty was not found.")
class AfterpartyGenerationNotFoundException : RuntimeException("Generation was not found.")
class AfterpartyResponseRequiredException : RuntimeException("A response is required to view attendees.")
class AfterpartyVotingClosedException : RuntimeException("Voting is closed.")
class AfterpartyEditClosedException : RuntimeException("Afterparty can no longer be edited.")
class AfterpartyUnavailableException(cause: Throwable) : RuntimeException("Afterparty data is temporarily unavailable.", cause)

enum class AfterpartyPeriod { UPCOMING, PAST }
enum class AfterpartyAppFilter { ALL, OPEN, CLOSED }
enum class AfterpartyAppScope { INVITED, SETTLEMENT }
enum class AfterpartyResponseFilter { ALL, ATTENDING, NOT_ATTENDING, UNANSWERED }
data class AfterpartyListAnchor(val startsAt: Instant, val id: Long)
data class AfterpartyRecipientAnchor(val respondedAt: Instant?, val id: Long)
data class AfterpartyPage<T, A>(val items: List<T>, val nextAnchor: A?)
data class AfterpartyCounts(val totalCount: Int, val attendingCount: Int, val notAttendingCount: Int) {
    val respondedCount: Int get() = attendingCount + notAttendingCount
    val unansweredCount: Int get() = totalCount - respondedCount
}
data class AfterpartySummary(
    val afterpartyId: Long, val generationId: Long, val generationNumber: Int,
    val definition: AfterpartyDefinition, val state: AfterpartyState, val counts: AfterpartyCounts,
)
data class AfterpartyAppListItem(val summary: AfterpartySummary, val response: AfterpartyResponse?)
data class AfterpartyAppDetail(val summary: AfterpartySummary, val response: AfterpartyResponse)
data class AfterpartyRecipient(
    val recipientId: Long, val userId: Long, val membershipId: Long, val name: String,
    val teamId: Long?, val teamName: String?, val position: Position?,
    val response: AfterpartyResponse, val respondedAt: Instant?,
)
data class AfterpartyRecipientPage(
    val totalCount: Int, val page: AfterpartyPage<AfterpartyRecipient, AfterpartyRecipientAnchor>,
)
data class AfterpartyGroup(
    val kind: AfterpartyGroupKind, val teamId: Long?, val name: String, val counts: AfterpartyCounts,
)
data class AfterpartySavedResponse(val recipientId: Long, val response: AfterpartyResponse, val respondedAt: Instant?)
data class CreateAfterpartyCommand(val generationId: Long, val staffId: Long, val definition: AfterpartyDefinition) {
    init { require(generationId > 0 && staffId > 0) { "Identifiers must be positive." } }
}

/** Replaces the editable fields; an omitted hyperlink change keeps the stored hyperlink. */
data class UpdateAfterpartyCommand(
    val afterpartyId: Long, val title: String, val content: String, val startsAt: Instant, val deadline: Instant,
    val hyperlinkChange: AfterpartyHyperlinkChange? = null,
) {
    init { require(afterpartyId > 0) { "Identifiers must be positive." } }
}

data class AfterpartyHyperlinkChange(val value: String?)

/** Implementations sample the clock after mutation locks, never before waiting on a row lock. */
interface AfterpartyPort {
    fun preview(generationId: Long, roles: Set<AfterpartyInvitationRole>): Int
    fun create(command: CreateAfterpartyCommand): AfterpartySummary
    /** Changes title, content, hyperlink and schedule; invitation roles, recipients and responses stay as created. */
    fun update(command: UpdateAfterpartyCommand): AfterpartySummary
    fun adminList(generationId: Long, period: AfterpartyPeriod, anchor: AfterpartyListAnchor?, limit: Int): AfterpartyPage<AfterpartySummary, AfterpartyListAnchor>
    fun adminDetail(afterpartyId: Long): AfterpartySummary
    fun groups(afterpartyId: Long): List<AfterpartyGroup>
    fun recipients(afterpartyId: Long, filter: AfterpartyResponseFilter, anchor: AfterpartyRecipientAnchor?, limit: Int): AfterpartyRecipientPage
    fun adminRespond(afterpartyId: Long, recipientId: Long, staffId: Long, response: AfterpartyResponse): AfterpartySavedResponse
    fun appList(userId: Long, filter: AfterpartyAppFilter, anchor: AfterpartyListAnchor?, limit: Int, scope: AfterpartyAppScope = AfterpartyAppScope.INVITED): AfterpartyPage<AfterpartyAppListItem, AfterpartyListAnchor>
    fun appDetail(afterpartyId: Long, userId: Long): AfterpartyAppDetail
    fun attendees(afterpartyId: Long, userId: Long, anchor: AfterpartyRecipientAnchor?, limit: Int): AfterpartyRecipientPage
    fun respond(afterpartyId: Long, userId: Long, response: AfterpartyResponse): AfterpartySavedResponse
}

class AfterpartyService(private val port: AfterpartyPort) {
    fun preview(generationId: Long, roles: Set<AfterpartyInvitationRole>): Int {
        ids(generationId); require(roles.isNotEmpty()); return port.preview(generationId, roles)
    }
    fun create(command: CreateAfterpartyCommand) = port.create(command)
    fun update(command: UpdateAfterpartyCommand) = port.update(command)
    fun adminList(generationId: Long, period: AfterpartyPeriod, anchor: AfterpartyListAnchor?) =
        ids(generationId).let { port.adminList(generationId, period, anchor, 20) }
    fun adminDetail(afterpartyId: Long) = ids(afterpartyId).let { port.adminDetail(afterpartyId) }
    fun groups(afterpartyId: Long) = ids(afterpartyId).let { port.groups(afterpartyId) }
    fun recipients(afterpartyId: Long, filter: AfterpartyResponseFilter, anchor: AfterpartyRecipientAnchor?) =
        ids(afterpartyId).let { port.recipients(afterpartyId, filter, anchor, 20) }
    fun adminRespond(afterpartyId: Long, recipientId: Long, staffId: Long, response: AfterpartyResponse) =
        ids(afterpartyId, recipientId, staffId).let { port.adminRespond(afterpartyId, recipientId, staffId, response) }
    fun appList(userId: Long, filter: AfterpartyAppFilter, anchor: AfterpartyListAnchor?, scope: AfterpartyAppScope = AfterpartyAppScope.INVITED) =
        ids(userId).let { port.appList(userId, filter, anchor, 20, scope) }
    fun appDetail(afterpartyId: Long, userId: Long) = ids(afterpartyId, userId).let { port.appDetail(afterpartyId, userId) }
    fun attendees(afterpartyId: Long, userId: Long, anchor: AfterpartyRecipientAnchor?) =
        ids(afterpartyId, userId).let { port.attendees(afterpartyId, userId, anchor, 20) }
    fun respond(afterpartyId: Long, userId: Long, response: AfterpartyResponse): AfterpartySavedResponse {
        ids(afterpartyId, userId)
        require(response != AfterpartyResponse.UNANSWERED) { "Users cannot cancel a response." }
        return port.respond(afterpartyId, userId, response)
    }
    private fun ids(vararg values: Long) { require(values.all { it > 0 }) { "Identifiers must be positive." } }
}
