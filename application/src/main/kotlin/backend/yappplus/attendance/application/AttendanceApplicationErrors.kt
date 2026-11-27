package backend.yappplus.attendance.application

import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId

sealed class AttendanceApplicationException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class AttendanceSessionNotFoundException(sessionId: SessionId) : AttendanceApplicationException(
    "Attendance session was not found: ${sessionId.value}.",
)

class AttendanceAlreadyStartedException : AttendanceApplicationException(
    "Attendance has already started for this session.",
)

class AttendanceNotStartedException : AttendanceApplicationException(
    "Attendance has not started for this session.",
)

class InvalidAttendanceCodeException : AttendanceApplicationException(
    "The submitted attendance code is invalid.",
)

class AttendanceUnavailableException : AttendanceApplicationException(
    "Attendance cannot be verified for this membership.",
)

class AttendanceVerificationWindowClosedException : AttendanceApplicationException(
    "Attendance code verification is outside the allowed session window.",
)

class AttendanceCodeStateUpdateFailedException : AttendanceApplicationException(
    "Attendance code state could not be updated.",
)

class AttendanceCodeReissueUnavailableException : AttendanceApplicationException(
    "Attendance code cannot be reissued after the session has ended or been closed.",
)
class AttendanceCodeNotSupportedException : AttendanceApplicationException(
    "TEAM attendance does not use an attendance code.",
)

class AttendancePersistenceException(cause: Throwable) : AttendanceApplicationException(
    "Attendance persistence operation failed.",
    cause,
) {
    init {
        println("DEBUG attendance persistence cause: ${cause.javaClass.name}: ${cause.message}")
    }
}

class AttendanceReportSessionNotFoundException : AttendanceApplicationException("There is no active session for this week.")
class AttendanceReportSessionConflictException : AttendanceApplicationException("More than one eligible Saturday session exists.")
class AttendanceReportSessionChangedException : AttendanceApplicationException("The report target session changed. Please retry.")
class AttendanceReportNotEligibleException : AttendanceApplicationException("Only PLAYER memberships can submit attendance reports.")
class AttendanceReportBlockedByCodeAuthenticationException : AttendanceApplicationException("A successful attendance code authentication already exists.")
class AttendanceReportWindowClosedException : AttendanceApplicationException("Attendance reports are outside the allowed time window.")

class AttendanceReportAlreadyExistsException : AttendanceApplicationException("An active report already exists for this session.")
