package backend.yappplus.attendance

import backend.yappplus.session.SessionType
import java.time.Instant

/** The shared window for a member's REGULAR check-in and TEAM photo submission. */
object AttendanceVerificationWindow {
    private const val OPEN_BEFORE_SECONDS = 20L * 60L

    fun isOpen(type: SessionType, startsAt: Instant, endsAt: Instant, now: Instant): Boolean {
        val opensAt = when (type) {
            SessionType.REGULAR -> startsAt.minusSeconds(OPEN_BEFORE_SECONDS)
            SessionType.TEAM -> startsAt
        }
        return !now.isBefore(opensAt) && now.isBefore(endsAt)
    }
}
