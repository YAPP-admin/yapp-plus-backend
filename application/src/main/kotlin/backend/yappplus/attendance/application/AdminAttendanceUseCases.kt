package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.StaffAttendanceSelection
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
    val selectedStatuses: Set<StaffAttendanceSelection> = emptySet(),
    val attendanceSelections: List<StaffAttendanceSelection> = emptyList(),
    val effectiveStatus: AttendanceDisplayStatus? = null,
    val correctedAt: Instant? = null,
    val latestReportTypes: List<String> = emptyList(),
    val latestReportSubmittedAt: Instant? = null,
)

data class AdminAttendanceList(val items: List<AdminAttendanceRow>, val nextCursor: Long?)

class ClosedAttendanceCorrectionException : RuntimeException("출석이 마감되어 출결 상태를 변경할 수 없습니다.")

interface AdminAttendancePort {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int): AdminAttendanceList
    fun overrideStatus(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, statuses: Set<StaffAttendanceSelection>, reason: String?, actor: StaffId)
    fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId)
    fun close(generationId: GenerationId, sessionId: Long, actor: StaffId)
    fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId)
}

class AdminAttendanceService(private val port: AdminAttendancePort) {
    fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int = 20) = port.list(generationId, sessionId, cursor, size)
    fun overrideStatus(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, statuses: Set<StaffAttendanceSelection>, reason: String?, actor: StaffId) = port.overrideStatus(generationId, sessionId, membershipId, statuses, reason, actor)
    fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId) = port.toggleBadge(generationId, sessionId, membershipId, enabled, actor)
    fun close(generationId: GenerationId, sessionId: Long, actor: StaffId) = port.close(generationId, sessionId, actor)
    fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId) = port.cancelClose(generationId, sessionId, actor)
}

class TeamAttendanceCloseBlockedException(val beforeEnd: Boolean) : RuntimeException(
    if (beforeEnd) "팀 세션 종료 후에 출석을 마감할 수 있습니다." else "아직 심사하지 않은 팀 출석 사진이 있습니다.",
)
