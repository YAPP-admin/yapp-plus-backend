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
    val earlyLeaveAt: Instant?,
    val status: AttendancePresenceStatus,
    val scoreDelta: Int?,
    val badgeVerified: Boolean,
    val badgeVerifiedAt: Instant?,
    val latestReportTypes: List<String> = emptyList(),
    val latestReportSubmittedAt: Instant? = null,
)

data class AdminAttendanceList(val items: List<AdminAttendanceRow>, val nextCursor: Long?)

interface AdminAttendancePort {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int): AdminAttendanceList
    fun overrideStatus(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, status: AttendancePresenceStatus, reason: String?, checkedInAt: Instant?, earlyLeaveAt: Instant?, actor: StaffId)
    fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId)
    fun close(generationId: GenerationId, sessionId: Long, actor: StaffId)
    fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId)
}

class AdminAttendanceService(private val port: AdminAttendancePort) {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int = 20) = port.list(generationId, sessionId, cursor, size)
    fun overrideStatus(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, status: AttendancePresenceStatus, reason: String?, checkedInAt: Instant?, earlyLeaveAt: Instant?, actor: StaffId) = port.overrideStatus(generationId, sessionId, membershipId, status, reason, checkedInAt, earlyLeaveAt, actor)
    fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId) = port.toggleBadge(generationId, sessionId, membershipId, enabled, actor)
    fun close(generationId: GenerationId, sessionId: Long, actor: StaffId) = port.close(generationId, sessionId, actor)
    fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId) = port.cancelClose(generationId, sessionId, actor)
}
