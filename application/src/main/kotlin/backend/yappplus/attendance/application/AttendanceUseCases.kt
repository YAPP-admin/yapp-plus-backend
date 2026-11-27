package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.session.SessionId
import backend.yappplus.staff.StaffId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import backend.yappplus.user.GenerationId
import java.time.Instant

data class StartAttendanceCommand(
    val sessionId: SessionId,
    val issuedByStaffId: StaffId,
    val generationId: GenerationId? = null,
)

data class AttendanceStarted(
    val code: AttendanceCode,
    val revision: Long,
    val targetPlayerCount: Int,
    val issuedAt: Instant,
)

fun interface StartAttendanceUseCase {
    fun startAttendance(command: StartAttendanceCommand): AttendanceStarted
}

data class ReissueAttendanceCodeCommand(
    val sessionId: SessionId,
    val issuedByStaffId: StaffId,
    val generationId: GenerationId? = null,
)

data class AttendanceCodeReissued(
    val code: AttendanceCode,
    val revision: Long,
    val issuedAt: Instant,
)

data class GetAttendanceCodeCommand(
    val sessionId: SessionId,
    val generationId: GenerationId? = null,
)

enum class AttendanceCodeStatus { NOT_ISSUED, ISSUED }

data class AttendanceCodeView(
    val status: AttendanceCodeStatus,
    val code: AttendanceCode?,
    val revision: Long?,
    val issuedAt: Instant?,
    val issuedByStaffId: StaffId?,
)

fun interface GetAttendanceCodeUseCase {
    fun getAttendanceCode(command: GetAttendanceCodeCommand): AttendanceCodeView
}

fun interface ReissueAttendanceCodeUseCase {
    fun reissueAttendanceCode(command: ReissueAttendanceCodeCommand): AttendanceCodeReissued
}

data class VerifyAttendanceCodeCommand(
    val sessionId: SessionId,
    val membershipId: MembershipId,
    val submittedCode: AttendanceCode,
    val userId: UserId? = null,
)

data class AttendanceVerified(
    val checkedInAt: Instant,
)

fun interface VerifyAttendanceCodeUseCase {
    fun verifyAttendanceCode(command: VerifyAttendanceCodeCommand): AttendanceVerified
}
