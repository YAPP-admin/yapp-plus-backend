package backend.yappplus.attendance

import java.time.Instant

/** The shared window for a member's REGULAR check-in and TEAM photo submission. */
object AttendanceVerificationWindow {
    private const val OPEN_BEFORE_SECONDS = 20L * 60L

    fun isOpen(startsAt: Instant, endsAt: Instant, now: Instant): Boolean =
        !now.isBefore(startsAt.minusSeconds(OPEN_BEFORE_SECONDS)) && now.isBefore(endsAt)
}
