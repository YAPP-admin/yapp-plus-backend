package backend.yappplus.session.application

import backend.yappplus.session.SessionId
import backend.yappplus.user.CohortId

class CohortNotFoundException(val cohortId: CohortId) : RuntimeException("Cohort was not found: ${cohortId.value}")

class SessionNotFoundException(val sessionId: SessionId) : RuntimeException("Session was not found: ${sessionId.value}")

class SessionDeleteConflictException(val sessionId: SessionId) :
    RuntimeException("Session cannot be deleted after attendance has started or been linked: ${sessionId.value}")

class SessionPersistenceException(cause: Throwable) : RuntimeException("Session persistence failed.", cause)
