package backend.yappplus.member.application

import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserName
import backend.yappplus.user.Position
import java.time.Instant

class AdminMemberGenerationNotFoundException : RuntimeException("Generation was not found.")
class AdminMemberNotFoundException : RuntimeException("Member was not found in the selected generation.")
class AdminMemberConflictException(message: String = "Member revision is stale.") : RuntimeException(message)
class AdminMemberIneligibleException : RuntimeException("Withdrawn or deleted membership cannot be corrected.")
class AdminMemberPersistenceException(cause: Throwable) : RuntimeException("Member data is temporarily unavailable.", cause)

data class AdminMemberFilter(val name: String?, val position: Position?, val teamId: Long?)
data class AdminMemberAnchor(val signedUpAt: Instant, val memberId: Long)
data class AdminPreviousActivity(val generationNumber: Int, val status: MembershipStatus, val position: Position?)
data class AdminMemberItem(
    val memberId: Long,
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val status: MembershipStatus,
    val previousActivities: List<AdminPreviousActivity>,
    val attendanceScore: Int?,
    val signedUpAt: Instant,
    val teamName: String?,
)
data class AdminMemberChange(
    val field: String,
    val before: String?,
    val after: String?,
    val changedByStaffId: Long,
    val changedAt: Instant,
)
data class AdminMemberDetail(
    val item: AdminMemberItem,
    val phoneNumber: String?,
    val revision: Long,
    val changes: List<AdminMemberChange>,
    val generationId: Long,
)
data class AdminMemberPage(val items: List<AdminMemberItem>, val nextAnchor: AdminMemberAnchor?)
data class AdminMemberTeamOption(val teamId: Long, val name: String, val playerMemberCount: Int)
data class CorrectAdminMemberCommand(
    val generationId: Long,
    val memberId: Long,
    val position: Position?,
    val status: MembershipStatus,
    val expectedRevision: Long,
    val actorStaffId: Long,
    val targetGenerationId: Long? = null,
    val name: String? = null,
) {
    init {
        require(generationId > 0 && memberId > 0 && actorStaffId > 0) { "Identifiers must be positive." }
        require(targetGenerationId == null || targetGenerationId > 0) { "Target generation id must be positive." }
        name?.let { UserName(it) }
        require(expectedRevision >= 0) { "Revision must be non-negative." }
        require(status != MembershipStatus.WITHDRAWN) { "WITHDRAWN is not editable." }
    }
}

interface AdminMemberManagementPort {
    fun list(generationId: Long, filter: AdminMemberFilter, anchor: AdminMemberAnchor?, limit: Int): AdminMemberPage
    fun detail(generationId: Long, memberId: Long): AdminMemberDetail
    fun teamOptions(generationId: Long): List<AdminMemberTeamOption>
    fun correct(command: CorrectAdminMemberCommand): AdminMemberDetail
}

class AdminMemberManagementService(private val port: AdminMemberManagementPort) {
    fun list(generationId: Long, filter: AdminMemberFilter, anchor: AdminMemberAnchor?): AdminMemberPage {
        require(generationId > 0) { "Generation id must be positive." }
        require(filter.name == null || filter.name.isNotBlank()) { "Name must not be blank." }
        require(filter.teamId == null || filter.teamId > 0) { "Team id must be positive." }
        return port.list(generationId, filter, anchor, 20)
    }

    fun detail(generationId: Long, memberId: Long): AdminMemberDetail {
        require(generationId > 0 && memberId > 0) { "Identifiers must be positive." }
        return port.detail(generationId, memberId)
    }

    fun teamOptions(generationId: Long): List<AdminMemberTeamOption> {
        require(generationId > 0) { "Generation id must be positive." }
        return port.teamOptions(generationId)
    }

    fun correct(command: CorrectAdminMemberCommand): AdminMemberDetail = port.correct(command)
}
