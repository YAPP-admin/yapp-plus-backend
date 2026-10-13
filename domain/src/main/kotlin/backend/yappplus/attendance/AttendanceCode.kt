package backend.yappplus.attendance

import backend.yappplus.session.CohortSession
import backend.yappplus.session.SessionId
import backend.yappplus.user.CohortId
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipId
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
    val cohortId: CohortId,
    currentCode: AttendanceCode,
    revision: Long,
    val firstIssuedAt: Instant,
    lastIssuedAt: Instant,
    lastIssuedByMembershipId: MembershipId,
) {
    var currentCode: AttendanceCode = currentCode
        private set

    var revision: Long = revision
        private set

    var lastIssuedAt: Instant = lastIssuedAt
        private set

    var lastIssuedByMembershipId: MembershipId = lastIssuedByMembershipId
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
        issuedBy: Membership,
        issuedAt: Instant,
    ) {
        requireAuthorizedIssuer(issuedBy, cohortId)
        require(newCode != currentCode) { "Reissued attendance code must differ from the current code." }
        require(issuedAt >= lastIssuedAt) { "Attendance code issue times must be chronological." }

        currentCode = newCode
        revision += 1
        lastIssuedAt = issuedAt
        lastIssuedByMembershipId = requireNotNull(issuedBy.id)
    }

    companion object {
        private const val INITIAL_REVISION = 1L

        fun issue(
            session: CohortSession,
            code: AttendanceCode,
            issuedBy: Membership,
            issuedAt: Instant,
        ): SessionAttendanceCodeState {
            session.requireAttendanceSupported()
            val sessionId = requireNotNull(session.id) { "Session must be persisted before issuing an attendance code." }
            requireAuthorizedIssuer(issuedBy, session.cohortId)

            return SessionAttendanceCodeState(
                sessionId = sessionId,
                cohortId = session.cohortId,
                currentCode = code,
                revision = INITIAL_REVISION,
                firstIssuedAt = issuedAt,
                lastIssuedAt = issuedAt,
                lastIssuedByMembershipId = requireNotNull(issuedBy.id),
            )
        }

        private fun requireAuthorizedIssuer(issuedBy: Membership, cohortId: CohortId) {
            require(issuedBy.id != null) { "Attendance code issuer must be persisted." }
            require(issuedBy.cohortId == cohortId && issuedBy.isAdmin) {
                "Attendance code must be issued by an admin in the same cohort."
            }
        }
    }
}
