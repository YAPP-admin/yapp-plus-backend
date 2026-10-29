package backend.yappplus.session.application

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import java.time.LocalDate

class GenerationNotFoundException(val generationId: GenerationId) : RuntimeException("Generation was not found: ${generationId.value}")

class SessionNotFoundException(val sessionId: SessionId) : RuntimeException("Session was not found: ${sessionId.value}")

class SessionDeleteConflictException(val sessionId: SessionId) :
    RuntimeException("Session cannot be deleted after attendance has started or been linked: ${sessionId.value}")

class SessionUpdateConflictException(val sessionId: SessionId) :
    RuntimeException("Session cannot be changed after attendance data has been linked.")

class SessionPersistenceException(cause: Throwable) : RuntimeException("Session persistence failed.", cause)

class SessionDateConflictException(
    val generationId: GenerationId,
    val date: LocalDate,
) : RuntimeException("An active session already exists for generation ${generationId.value} on $date.")

class ActiveGenerationConflictException : RuntimeException("More than one active generation exists.")

class CurrentGenerationNotFoundException : RuntimeException("No generation is active today.")

class CurrentWeekSessionConflictException : RuntimeException("More than one active session exists for the current Saturday.")
