package backend.yappplus.attendance

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import java.time.Instant

@JvmInline
value class AttendanceCode(val value: Int) {
    init {
        require(value in MIN_VALUE..MAX_VALUE) {
            "Attendance code must be a four-digit integer."
        }
    }

    private companion object {
        const val MIN_VALUE = 1_000
        const val MAX_VALUE = 9_999
    }
}

class SessionAttendanceCodeState(
    val sessionId: SessionId,
    val generationId: GenerationId,
    currentCode: AttendanceCode,
    revision: Long,
    val firstIssuedAt: Instant,
    lastIssuedAt: Instant,
    lastIssuedByUserId: UserId,
) {
    var currentCode: AttendanceCode = currentCode
        private set

    var revision: Long = revision
        private set

    var lastIssuedAt: Instant = lastIssuedAt
        private set

    var lastIssuedByUserId: UserId = lastIssuedByUserId
        private set

    init {
        require(revision >= INITIAL_REVISION) { "Attendance code revision must be positive." }
        require(lastIssuedAt >= firstIssuedAt) {
            "Last attendance code issue time must not be before the first issue time."
        }
    }

    fun matches(candidate: AttendanceCode): Boolean = currentCode == candidate

    fun reissue(
        newCode: AttendanceCode,
        issuedByUserId: UserId,
        issuedAt: Instant,
    ) {
        require(newCode != currentCode) { "Reissued attendance code must differ from the current code." }
        require(issuedAt >= lastIssuedAt) { "Attendance code issue times must be chronological." }

        currentCode = newCode
        revision += 1
        lastIssuedAt = issuedAt
        lastIssuedByUserId = issuedByUserId
    }

    companion object {
        private const val INITIAL_REVISION = 1L

        fun issue(
            session: GenerationSession,
            code: AttendanceCode,
            issuedByUserId: UserId,
            issuedAt: Instant,
        ): SessionAttendanceCodeState {
            session.requireAttendanceSupported()
            val sessionId = requireNotNull(session.id) { "Session must be persisted before issuing an attendance code." }
            return SessionAttendanceCodeState(
                sessionId = sessionId,
                generationId = session.generationId,
                currentCode = code,
                revision = INITIAL_REVISION,
                firstIssuedAt = issuedAt,
                lastIssuedAt = issuedAt,
                lastIssuedByUserId = issuedByUserId,
            )
        }
    }
}
