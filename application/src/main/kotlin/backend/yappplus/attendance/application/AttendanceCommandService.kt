package backend.yappplus.attendance.application

import backend.yappplus.attendance.SessionAttendanceCodeState
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceVerificationWindow
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.AttendanceEventWritePort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.session.SessionType
import java.time.Clock

class AttendanceCommandService(
    private val attendanceCommandPort: AttendanceCommandPort,
    private val transactionRunner: TransactionRunner,
    private val attendanceCodeGenerator: AttendanceCodeGenerator,
    private val attendanceEventWritePort: AttendanceEventWritePort,
    private val clock: Clock,
) : StartAttendanceUseCase, ReissueAttendanceCodeUseCase, GetAttendanceCodeUseCase, VerifyAttendanceCodeUseCase {
    override fun startAttendance(command: StartAttendanceCommand): AttendanceStarted = transactionRunner.required {
        val session = attendanceCommandPort.findSessionForUpdate(command.sessionId)
            ?: throw AttendanceSessionNotFoundException(command.sessionId)
        requireGeneration(session, command.generationId)
        if (session.type == SessionType.TEAM) throw AttendanceCodeNotSupportedException()
        if (attendanceCommandPort.findCodeStateForUpdate(command.sessionId) != null) {
            throw AttendanceAlreadyStartedException()
        }
        val issuedAt = clock.instant()
        val state = SessionAttendanceCodeState.issue(
            session = session,
            code = attendanceCodeGenerator.generate(excluding = null),
            issuedByStaffId = command.issuedByStaffId,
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
        if (session.type == SessionType.TEAM) throw AttendanceCodeNotSupportedException()
        if (session.attendanceClosedAt != null || !clock.instant().isBefore(session.endsAt)) {
            throw AttendanceCodeReissueUnavailableException()
        }
        val state = attendanceCommandPort.findCodeStateForUpdate(command.sessionId)
            ?: throw AttendanceNotStartedException()
        val expectedRevision = state.revision
        state.reissue(
            newCode = attendanceCodeGenerator.generate(excluding = state.currentCode),
            issuedByStaffId = command.issuedByStaffId,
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
                AttendanceCodeView(AttendanceCodeStatus.ISSUED, state.currentCode, state.revision, state.lastIssuedAt, state.lastIssuedByStaffId)
            } ?: AttendanceCodeView(AttendanceCodeStatus.NOT_ISSUED, null, null, null, null)
        }

    override fun verifyAttendanceCode(command: VerifyAttendanceCodeCommand): AttendanceVerified =
        transactionRunner.required {
            val session = attendanceCommandPort.findSessionForUpdate(command.sessionId)
                ?: throw AttendanceSessionNotFoundException(command.sessionId)
            if (session.type == SessionType.TEAM) throw AttendanceUnavailableException()
            val checkedInAt = attendanceCommandPort.currentInstant()
            if (command.userId != null && !AttendanceVerificationWindow.isOpen(session.type, session.startsAt, session.endsAt, checkedInAt)) {
                throw AttendanceVerificationWindowClosedException()
            }
            val state = attendanceCommandPort.findCodeStateForShare(command.sessionId)
                ?: throw AttendanceNotStartedException()
            if (!state.matches(command.submittedCode)) {
                throw InvalidAttendanceCodeException()
            }

            val membershipId = command.userId?.let {
                attendanceCommandPort.findPlayerMembershipId(command.sessionId, it)
                    ?: throw AttendanceUnavailableException()
            } ?: command.membershipId
            val status = when {
                checkedInAt < session.startsAt.plusSeconds(60) -> AttendancePresenceStatus.PRESENT
                checkedInAt <= session.startsAt.plusSeconds(60 * 60) -> AttendancePresenceStatus.LATE_ONE_HOUR
                checkedInAt <= session.startsAt.plusSeconds(3 * 60 * 60) -> AttendancePresenceStatus.LATE_THREE_HOUR
                else -> AttendancePresenceStatus.ABSENT
            }
            if (
                !attendanceCommandPort.checkInIfUndecidedWithStatus(
                    sessionId = command.sessionId,
                    membershipId = membershipId,
                    checkedInAt = checkedInAt,
                    status = status,
                )
            ) {
                throw AttendanceUnavailableException()
            }

            attendanceEventWritePort.codeCheckIn(command.sessionId, membershipId, checkedInAt, status, command.userId != null)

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
