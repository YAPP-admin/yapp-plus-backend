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
) : StartAttendanceUseCase, ReissueAttendanceCodeUseCase, GetAttendanceCodeUseCase, VerifyAttendanceCodeUseCase {
    override fun startAttendance(command: StartAttendanceCommand): AttendanceStarted = transactionRunner.required {
        val session = attendanceCommandPort.findSessionForUpdate(command.sessionId)
            ?: throw AttendanceSessionNotFoundException(command.sessionId)
        requireGeneration(session, command.generationId)
        if (attendanceCommandPort.findCodeStateForUpdate(command.sessionId) != null) {
            throw AttendanceAlreadyStartedException()
        }
        val issuedAt = clock.instant()
        val state = SessionAttendanceCodeState.issue(
            session = session,
            code = attendanceCodeGenerator.generate(excluding = null),
            issuedByUserId = command.issuedByUserId,
            issuedAt = issuedAt,
        )

        attendanceCommandPort.insertCodeState(state)
        val targetPlayerCount = attendanceCommandPort.createPlayerAttendanceSnapshot(session)

        AttendanceStarted(
            code = state.currentCode,
            revision = state.revision,
            targetPlayerCount = targetPlayerCount,
            issuedAt = state.lastIssuedAt,
        )
    }

    override fun reissueAttendanceCode(
        command: ReissueAttendanceCodeCommand,
    ): AttendanceCodeReissued = transactionRunner.required {
        val session = attendanceCommandPort.findSessionForUpdate(command.sessionId)
            ?: throw AttendanceSessionNotFoundException(command.sessionId)
        requireGeneration(session, command.generationId)
        if (session.attendanceClosedAt != null || !clock.instant().isBefore(session.endsAt)) {
            throw AttendanceCodeReissueUnavailableException()
        }
        val state = attendanceCommandPort.findCodeStateForUpdate(command.sessionId)
            ?: throw AttendanceNotStartedException()
        val expectedRevision = state.revision
        state.reissue(
            newCode = attendanceCodeGenerator.generate(excluding = state.currentCode),
            issuedByUserId = command.issuedByUserId,
            issuedAt = clock.instant(),
        )
        if (!attendanceCommandPort.updateCodeState(state, expectedRevision)) {
            throw AttendanceCodeStateUpdateFailedException()
        }

        AttendanceCodeReissued(state.currentCode, state.revision, state.lastIssuedAt)
    }

    override fun getAttendanceCode(command: GetAttendanceCodeCommand): AttendanceCodeView =
        transactionRunner.required {
            val session = attendanceCommandPort.findSessionForShare(command.sessionId)
                ?: throw AttendanceSessionNotFoundException(command.sessionId)
            requireGeneration(session, command.generationId)
            attendanceCommandPort.findCodeStateForShare(command.sessionId)?.let { state ->
                AttendanceCodeView(AttendanceCodeStatus.ISSUED, state.currentCode, state.revision, state.lastIssuedAt, state.lastIssuedByUserId)
            } ?: AttendanceCodeView(AttendanceCodeStatus.NOT_ISSUED, null, null, null, null)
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

    private fun requireGeneration(
        session: backend.yappplus.session.GenerationSession,
        generationId: backend.yappplus.user.GenerationId?,
    ) {
        if (generationId != null && session.generationId != generationId) {
            throw AttendanceSessionNotFoundException(requireNotNull(session.id))
        }
    }
}
