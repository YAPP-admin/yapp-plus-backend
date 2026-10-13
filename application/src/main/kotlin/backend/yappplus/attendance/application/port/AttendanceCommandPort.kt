package backend.yappplus.attendance.application.port

import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.session.CohortSession
import backend.yappplus.session.SessionId
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipId
import java.time.Instant

interface AttendanceCommandPort {
    fun findSessionForUpdate(sessionId: SessionId): CohortSession?

    fun findSessionForShare(sessionId: SessionId): CohortSession?

    fun findMembershipForShare(membershipId: MembershipId): Membership?

    fun findCodeStateForUpdate(sessionId: SessionId): SessionAttendanceCodeState?

    fun findCodeStateForShare(sessionId: SessionId): SessionAttendanceCodeState?

    fun insertCodeState(state: SessionAttendanceCodeState)

    fun updateCodeState(
        state: SessionAttendanceCodeState,
        expectedRevision: Long,
    ): Boolean

    fun createPlayerAttendanceSnapshot(session: CohortSession): Int

    fun checkInIfUndecided(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
    ): Boolean
}
