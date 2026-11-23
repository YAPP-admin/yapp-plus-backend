package backend.yappplus.attendance.application

import backend.yappplus.user.Position
import backend.yappplus.user.UserId

data class UserTeamMemberView(val membershipId: Long, val userId: Long, val name: String, val position: Position?)
data class UserTeamMembersView(val teamId: Long, val teamName: String, val members: List<UserTeamMemberView>)
fun interface UserTeamMembersQueryPort {
    fun findMembers(sessionId: Long, userId: UserId): UserTeamMembersView
}
class UserTeamMembersQueryService(private val port: UserTeamMembersQueryPort) {
    fun find(sessionId: Long, userId: UserId): UserTeamMembersView = port.findMembers(sessionId, userId)
}
