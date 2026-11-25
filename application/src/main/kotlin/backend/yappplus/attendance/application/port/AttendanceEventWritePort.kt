package backend.yappplus.attendance.application.port

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId
import java.time.Instant

/** The successful CODE transition and its event must participate in the same transaction. */
interface AttendanceEventWritePort {
    fun codeCheckIn(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
        status: AttendancePresenceStatus,
        appUser: Boolean,
    )
}
