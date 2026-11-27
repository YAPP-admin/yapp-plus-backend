package backend.yappplus.attendance

import java.time.Instant

/** Submission eligibility is separate from the absence report's 48-hour scoring deadline. */
object AttendanceReportSubmissionWindow {
    fun isOpen(startsAt: Instant, attendanceClosedAt: Instant?, submittedAt: Instant): Boolean =
        attendanceClosedAt == null && submittedAt.isBefore(startsAt)
}
