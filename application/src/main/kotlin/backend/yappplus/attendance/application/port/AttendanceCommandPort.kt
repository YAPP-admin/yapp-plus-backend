package backend.yappplus.attendance.application.port

import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import java.time.Instant

interface AttendanceCommandPort {
    fun currentInstant(): Instant

    fun findSessionForUpdate(sessionId: SessionId): GenerationSession?

    fun findSessionForShare(sessionId: SessionId): GenerationSession?

    fun findCodeStateForUpdate(sessionId: SessionId): SessionAttendanceCodeState?

    fun findCodeStateForShare(sessionId: SessionId): SessionAttendanceCodeState?

    fun insertCodeState(state: SessionAttendanceCodeState)

    fun updateCodeState(
        state: SessionAttendanceCodeState,
        expectedRevision: Long,
    ): Boolean

    fun createPlayerAttendanceSnapshot(session: GenerationSession): Int

    fun checkInIfUndecided(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
    ): Boolean

    fun findPlayerMembershipId(sessionId: SessionId, userId: UserId): MembershipId? = null

    fun checkInIfUndecidedWithStatus(
        sessionId: SessionId,
        membershipId: MembershipId,
        checkedInAt: Instant,
        status: AttendancePresenceStatus,
    ): Boolean = checkInIfUndecided(sessionId, membershipId, checkedInAt)
}
