package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import java.time.Instant

data class AdminAttendanceRow(
    val membershipId: Long,
    val userName: String,
    val position: String?,
    val latestReportType: String?,
    val latestReportReason: String?,
    val checkedInAt: Instant?,
    val status: AttendancePresenceStatus,
    val scoreDelta: Int?,
    val badgeVerified: Boolean,
    val badgeVerifiedAt: Instant?,
)

data class AdminAttendanceList(val items: List<AdminAttendanceRow>, val nextCursor: Long?)

interface AdminAttendancePort {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int): AdminAttendanceList
    fun overrideStatus(sessionId: Long, membershipId: MembershipId, status: AttendancePresenceStatus, reason: String?, earlyLeaveAt: Instant?, actor: StaffId)
    fun toggleBadge(sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId)
    fun close(sessionId: Long, actor: StaffId)
    fun cancelClose(sessionId: Long, actor: StaffId)
}

class AdminAttendanceService(private val port: AdminAttendancePort) {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int = 20) = port.list(generationId, sessionId, cursor, size)
    fun overrideStatus(sessionId: Long, membershipId: MembershipId, status: AttendancePresenceStatus, reason: String?, earlyLeaveAt: Instant?, actor: StaffId) = port.overrideStatus(sessionId, membershipId, status, reason, earlyLeaveAt, actor)
    fun toggleBadge(sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId) = port.toggleBadge(sessionId, membershipId, enabled, actor)
    fun close(sessionId: Long, actor: StaffId) = port.close(sessionId, actor)
    fun cancelClose(sessionId: Long, actor: StaffId) = port.cancelClose(sessionId, actor)
}
