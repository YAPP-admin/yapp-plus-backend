package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.user.Position
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

enum class AttendanceDetailEventType {
    REPORT_SUBMITTED, APP_CHECK_IN, CODE_CHECK_IN, BADGE_DISTRIBUTED, BADGE_CANCELLED,
    STAFF_CORRECTION, TEAM_PHOTO_DECISION,
}

data class AttendanceDetailLatestReport(
    val type: String,
    val reason: String?,
    val submittedAt: Instant,
    val types: List<String> = listOf(type),
)

data class AttendanceDetailSummary(
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val latestReport: AttendanceDetailLatestReport?,
    val rawAttendanceStatus: AttendancePresenceStatus?,
    val badgeDistributed: Boolean,
    val badgeDistributedAt: Instant?,
    val selectedStatuses: Set<StaffAttendanceSelection> = emptySet(),
    val effectiveStatus: AttendanceDisplayStatus? = null,
    val correctedAt: Instant? = null,
)

data class AttendanceDetailEvent(
    val eventId: Long,
    val type: AttendanceDetailEventType,
    val occurredAt: Instant,
    val legacy: Boolean,
    val reportType: String? = null,
    val reason: String? = null,
    val checkedInAt: Instant? = null,
    val earlyLeaveAt: Instant? = null,
    val previousStatus: AttendancePresenceStatus? = null,
    val nextStatus: AttendancePresenceStatus? = null,
    val badgeDistributed: Boolean? = null,
    val photoId: Long? = null,
    val photoDecision: String? = null,
    val photoSelected: Boolean? = null,
    val applied: Boolean? = null,
    val actorStaffId: Long? = null,
    val previousSelectedStatuses: Set<StaffAttendanceSelection> = emptySet(),
    val nextSelectedStatuses: Set<StaffAttendanceSelection> = emptySet(),
    val automaticPhotoDecision: Boolean = false,
)

data class AttendanceDetailCursor(val occurredAt: Instant, val eventId: Long)
data class AttendanceDetailSnapshot(val summary: AttendanceDetailSummary, val events: List<AttendanceDetailEvent>)
data class AttendanceDetailPage(val summary: AttendanceDetailSummary, val items: List<AttendanceDetailEvent>, val nextCursor: String?)

interface AdminAttendanceDetailQueryPort {
    fun find(generationId: Long, sessionId: Long, membershipId: Long, cursor: AttendanceDetailCursor?, limit: Int): AttendanceDetailSnapshot?
}

class AttendanceDetailNotFoundException : RuntimeException("Attendance detail was not found.")
class InvalidAttendanceDetailCursorException : RuntimeException("Attendance detail cursor is invalid.")

class AdminAttendanceDetailService(private val port: AdminAttendanceDetailQueryPort) {
    fun get(generationId: Long, sessionId: Long, membershipId: Long, cursor: String?): AttendanceDetailPage {
        if (generationId <= 0 || sessionId <= 0 || membershipId <= 0) throw AttendanceDetailNotFoundException()
        val position = cursor?.let { decode(it, generationId, sessionId, membershipId) }
        val snapshot = port.find(generationId, sessionId, membershipId, position, PAGE_SIZE + 1)
            ?: throw AttendanceDetailNotFoundException()
        val items = snapshot.events.take(PAGE_SIZE)
        val next = if (snapshot.events.size > PAGE_SIZE) items.lastOrNull()?.let {
            encode(generationId, sessionId, membershipId, it.occurredAt, it.eventId)
        } else null
        return AttendanceDetailPage(snapshot.summary, items, next)
    }

    private fun decode(raw: String, generationId: Long, sessionId: Long, membershipId: Long): AttendanceDetailCursor {
        if (raw.isEmpty() || raw.length > 512 || !BASE64_URL.matches(raw)) throw InvalidAttendanceDetailCursorException()
        val bytes = try { Base64.getUrlDecoder().decode(raw) } catch (_: IllegalArgumentException) {
            throw InvalidAttendanceDetailCursorException()
        }
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != raw) throw InvalidAttendanceDetailCursorException()
        val pieces = String(bytes, StandardCharsets.UTF_8).split('|')
        if (pieces.size != 6 || pieces[0] != "v1" || pieces[1] != generationId.toString() ||
            pieces[2] != sessionId.toString() || pieces[3] != membershipId.toString()) {
            throw InvalidAttendanceDetailCursorException()
        }
        val occurredAt = try { Instant.parse(pieces[4]) } catch (_: RuntimeException) { throw InvalidAttendanceDetailCursorException() }
        val year = try { occurredAt.atOffset(ZoneOffset.UTC).year } catch (_: RuntimeException) { throw InvalidAttendanceDetailCursorException() }
        if (year !in 1..9999 || occurredAt.toString() != pieces[4]) throw InvalidAttendanceDetailCursorException()
        val eventId = pieces[5].toLongOrNull()?.takeIf { it > 0 } ?: throw InvalidAttendanceDetailCursorException()
        if (pieces[5] != eventId.toString()) throw InvalidAttendanceDetailCursorException()
        return AttendanceDetailCursor(occurredAt, eventId)
    }

    private fun encode(generationId: Long, sessionId: Long, membershipId: Long, at: Instant, id: Long): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            "v1|$generationId|$sessionId|$membershipId|$at|$id".toByteArray(StandardCharsets.UTF_8),
        )

    private companion object {
        const val PAGE_SIZE = 20
        val BASE64_URL = Regex("[A-Za-z0-9_-]+")
    }
}
