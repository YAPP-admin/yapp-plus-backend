package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import java.time.Instant

data class StartAttendanceCommand(
    val sessionId: SessionId,
    val issuedByUserId: UserId,
)

data class AttendanceStarted(
    val code: AttendanceCode,
    val revision: Long,
    val targetPlayerCount: Int,
)

fun interface StartAttendanceUseCase {
    fun startAttendance(command: StartAttendanceCommand): AttendanceStarted
}

data class ReissueAttendanceCodeCommand(
    val sessionId: SessionId,
    val issuedByUserId: UserId,
)

data class AttendanceCodeReissued(
    val code: AttendanceCode,
    val revision: Long,
)

fun interface ReissueAttendanceCodeUseCase {
    fun reissueAttendanceCode(command: ReissueAttendanceCodeCommand): AttendanceCodeReissued
}

data class VerifyAttendanceCodeCommand(
    val sessionId: SessionId,
    val membershipId: MembershipId,
    val submittedCode: AttendanceCode,
)

data class AttendanceVerified(
    val checkedInAt: Instant,
)

fun interface VerifyAttendanceCodeUseCase {
    fun verifyAttendanceCode(command: VerifyAttendanceCodeCommand): AttendanceVerified
}
