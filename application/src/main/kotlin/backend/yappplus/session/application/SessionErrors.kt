package backend.yappplus.session.application

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId

class GenerationNotFoundException(val generationId: GenerationId) : RuntimeException("Generation was not found: ${generationId.value}")

class SessionNotFoundException(val sessionId: SessionId) : RuntimeException("Session was not found: ${sessionId.value}")

class SessionDeleteConflictException(val sessionId: SessionId) :
    RuntimeException("Session cannot be deleted after attendance has started or been linked: ${sessionId.value}")

class SessionPersistenceException(cause: Throwable) : RuntimeException("Session persistence failed.", cause)
