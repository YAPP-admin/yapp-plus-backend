package backend.yappplus.attendance.application

import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.TransactionRunner
import java.time.Clock

class AttendanceCommandService(
    private val attendanceCommandPort: AttendanceCommandPort,
    private val transactionRunner: TransactionRunner,
    private val attendanceCodeGenerator: AttendanceCodeGenerator,
    private val clock: Clock,
) : StartAttendanceUseCase, ReissueAttendanceCodeUseCase, VerifyAttendanceCodeUseCase {
    override fun startAttendance(command: StartAttendanceCommand): AttendanceStarted = transactionRunner.required {
        val session = attendanceCommandPort.findSessionForUpdate(command.sessionId)
            ?: throw AttendanceSessionNotFoundException(command.sessionId)
        if (attendanceCommandPort.findCodeStateForUpdate(command.sessionId) != null) {
            throw AttendanceAlreadyStartedException()
        }
        val issuer = attendanceCommandPort.findMembershipForShare(command.issuedByMembershipId)
            ?: throw AttendanceMembershipNotFoundException(command.issuedByMembershipId)
        val state = SessionAttendanceCodeState.issue(
            session = session,
            code = attendanceCodeGenerator.generate(excluding = null),
            issuedBy = issuer,
            issuedAt = clock.instant(),
        )

        attendanceCommandPort.insertCodeState(state)
        val targetPlayerCount = attendanceCommandPort.createPlayerAttendanceSnapshot(session)

        AttendanceStarted(
            code = state.currentCode,
            revision = state.revision,
            targetPlayerCount = targetPlayerCount,
        )
    }

    override fun reissueAttendanceCode(
        command: ReissueAttendanceCodeCommand,
    ): AttendanceCodeReissued = transactionRunner.required {
        attendanceCommandPort.findSessionForUpdate(command.sessionId)
            ?: throw AttendanceSessionNotFoundException(command.sessionId)
        val state = attendanceCommandPort.findCodeStateForUpdate(command.sessionId)
            ?: throw AttendanceNotStartedException()
        val issuer = attendanceCommandPort.findMembershipForShare(command.issuedByMembershipId)
            ?: throw AttendanceMembershipNotFoundException(command.issuedByMembershipId)
        val expectedRevision = state.revision
        state.reissue(
            newCode = attendanceCodeGenerator.generate(excluding = state.currentCode),
            issuedBy = issuer,
            issuedAt = clock.instant(),
        )
        if (!attendanceCommandPort.updateCodeState(state, expectedRevision)) {
            throw AttendanceCodeStateUpdateFailedException()
        }

        AttendanceCodeReissued(state.currentCode, state.revision)
    }

    override fun verifyAttendanceCode(command: VerifyAttendanceCodeCommand): AttendanceVerified =
        transactionRunner.required {
            attendanceCommandPort.findSessionForShare(command.sessionId)
                ?: throw AttendanceSessionNotFoundException(command.sessionId)
            val state = attendanceCommandPort.findCodeStateForShare(command.sessionId)
                ?: throw AttendanceNotStartedException()
            if (!state.matches(command.submittedCode)) {
                throw InvalidAttendanceCodeException()
            }

            val checkedInAt = clock.instant()
            if (
                !attendanceCommandPort.checkInIfUndecided(
                    sessionId = command.sessionId,
                    membershipId = command.membershipId,
                    checkedInAt = checkedInAt,
                )
            ) {
                throw AttendanceUnavailableException()
            }

            AttendanceVerified(checkedInAt)
        }
}
