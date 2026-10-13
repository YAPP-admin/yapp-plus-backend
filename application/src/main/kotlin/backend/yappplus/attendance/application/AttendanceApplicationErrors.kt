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

class AttendanceMembershipNotFoundException(membershipId: MembershipId) : AttendanceApplicationException(
    "Attendance membership was not found: ${membershipId.value}.",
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

class AttendanceCodeStateUpdateFailedException : AttendanceApplicationException(
    "Attendance code state could not be updated.",
)

class AttendancePersistenceException(cause: Throwable) : AttendanceApplicationException(
    "Attendance persistence operation failed.",
    cause,
)
