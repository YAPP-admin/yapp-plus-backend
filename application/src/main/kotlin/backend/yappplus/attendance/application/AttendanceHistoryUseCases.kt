package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.AttendanceReportTimes
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.attendance.StaffAttendanceOverride
import backend.yappplus.session.SessionType
import backend.yappplus.user.UserId
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.util.Base64

class InvalidAttendanceHistoryCursorException : RuntimeException("Attendance history cursor is invalid.")

enum class TeamAttendanceDecisionStatus { NOT_SUBMITTED, NOT_SELECTED, PENDING, APPROVED, REJECTED }

data class AttendanceHistoryItem(
    val sessionId: Long,
    val sessionName: String,
    val attendanceDetails: List<String>,
    val staffDecisionStatus: TeamAttendanceDecisionStatus?,
)

data class AttendanceHistorySummary(val totalSessionCount: Int, val startedSessionCount: Int)
data class AttendanceHistoryView(val summary: AttendanceHistorySummary, val items: List<AttendanceHistoryItem>, val nextCursor: String?)

data class AttendanceHistoryAnchor(val userId: Long, val generationId: Long, val startsAt: Instant, val sessionId: Long)

data class AttendanceHistoryRow(
    val sessionId: Long,
    val sessionName: String,
    val sessionType: SessionType,
    val startsAt: Instant,
    val endsAt: Instant,
    val closed: Boolean,
    val presenceStatus: AttendancePresenceStatus,
    val staffOverrideStatus: AttendancePresenceStatus?,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
    val photoStatus: String?,
    val photoSelected: Boolean?,
    val staffOverridePolicyVersion: AttendanceScorePolicyVersion = AttendanceScorePolicyVersion.LEGACY,
    val explicitStaffOverride: StaffAttendanceOverride? = null,
    val normalPresentFromTeamPhoto: Boolean = false,
    val reports: AttendanceReportTimes = AttendanceReportTimes(),
)

data class AttendanceHistoryQueryResult(
    val generationId: Long?,
    val summary: AttendanceHistorySummary,
    val rows: List<AttendanceHistoryRow>,
)

fun interface AttendanceHistoryQueryPort {
    fun find(userId: UserId, now: Instant, anchor: AttendanceHistoryAnchor?, limit: Int): AttendanceHistoryQueryResult
}

fun interface FindAttendanceHistoryUseCase {
    fun find(userId: UserId, cursor: String?): AttendanceHistoryView
}

class AttendanceHistoryService(
    private val port: AttendanceHistoryQueryPort,
    private val clock: Clock,
) : FindAttendanceHistoryUseCase {
    override fun find(userId: UserId, cursor: String?): AttendanceHistoryView {
        val anchor = cursor?.let(::decode)
        if (anchor != null && anchor.userId != userId.value) throw InvalidAttendanceHistoryCursorException()
        val result = port.find(userId, clock.instant(), anchor, PAGE_SIZE + 1)
        if (anchor != null && anchor.generationId != result.generationId) throw InvalidAttendanceHistoryCursorException()
        val page = result.rows.take(PAGE_SIZE)
        return AttendanceHistoryView(
            summary = result.summary,
            items = page.map { row ->
                AttendanceHistoryItem(
                    row.sessionId,
                    row.sessionName,
                    details(
                        AttendanceScoreInput(
                            row.startsAt, row.endsAt, row.presenceStatus, row.checkedInAt,
                            row.earlyLeaveAt, reports = row.reports, closed = row.closed, staffOverrideStatus = row.staffOverrideStatus,
                            staffOverridePolicyVersion = row.staffOverridePolicyVersion,
                            explicitStaffOverride = row.explicitStaffOverride,
                            normalPresentFromTeamPhoto = row.normalPresentFromTeamPhoto,
                        ),
                    ),
                    if (row.sessionType == SessionType.REGULAR) null else when {
                        row.photoStatus == null -> TeamAttendanceDecisionStatus.NOT_SUBMITTED
                        row.photoSelected == false -> TeamAttendanceDecisionStatus.NOT_SELECTED
                        else -> TeamAttendanceDecisionStatus.valueOf(row.photoStatus)
                    },
                )
            },
            nextCursor = if (result.rows.size > PAGE_SIZE) page.lastOrNull()?.let { row ->
                encode(AttendanceHistoryAnchor(userId.value, requireNotNull(result.generationId), row.startsAt, row.sessionId))
            } else null,
        )
    }

    private fun details(input: AttendanceScoreInput): List<String> {
        input.explicitStaffOverride?.let { return it.statuses.sortedBy { status -> status.ordinal }.map { status -> status.name } }
        val summary = AttendanceScore.displayStatus(input)
        if (summary == AttendanceDisplayStatus.EXCUSED_ABSENCE || summary == AttendanceDisplayStatus.UNDECIDED) {
            return listOf(summary.name)
        }
        val incidents = AttendanceScore.evaluate(input).incidents
        return if (incidents.isNotEmpty()) {
            incidents.map { incident ->
                StaffAttendanceSelection.entries.single { it.incident == incident.type && it.deduction == incident.delta }.name
            }
        } else {
            listOf(if (summary == AttendanceDisplayStatus.PRESENT) "PRESENT" else "UNDECIDED")
        }
    }

    private fun decode(value: String): AttendanceHistoryAnchor {
        val parts = runCatching { String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split('|') }
            .getOrElse { throw InvalidAttendanceHistoryCursorException() }
        if (parts.size != 5 || parts[0] != "v1") throw InvalidAttendanceHistoryCursorException()
        return runCatching { AttendanceHistoryAnchor(parts[1].toLong(), parts[2].toLong(), Instant.parse(parts[3]), parts[4].toLong()) }
            .getOrElse { throw InvalidAttendanceHistoryCursorException() }
            .also { if (it.userId <= 0 || it.generationId <= 0 || it.sessionId <= 0) throw InvalidAttendanceHistoryCursorException() }
    }

    private fun encode(anchor: AttendanceHistoryAnchor): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        "v1|${anchor.userId}|${anchor.generationId}|${anchor.startsAt}|${anchor.sessionId}".toByteArray(StandardCharsets.UTF_8),
    )

    private companion object { const val PAGE_SIZE = 20 }
}
