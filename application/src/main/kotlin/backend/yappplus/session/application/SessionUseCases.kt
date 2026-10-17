package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import java.time.LocalDate
import java.time.LocalTime
import java.time.DayOfWeek
import java.time.ZoneId

data class CreateSessionCommand(
    val generationId: GenerationId,
    val name: String,
    val location: String,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
)

data class SessionListQuery(
    val generationId: GenerationId,
    val type: SessionType? = null,
)

data class SessionAttendanceSummary(
    val status: SessionAttendanceStatus,
    val totalCount: Int,
    val presentCount: Int,
    val absentCount: Int,
    val undecidedCount: Int,
)

enum class SessionAttendanceStatus {
    NOT_APPLICABLE,
    NOT_STARTED,
    STARTED,
}

data class SessionView(
    val sessionId: SessionId,
    val name: String,
    val location: String,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val attendanceSummary: SessionAttendanceSummary,
)

data class SessionListView(
    val totalCount: Int,
    val allCount: Int,
    val offlineCount: Int,
    val teamCount: Int,
    val sessions: List<SessionView>,
)

interface CreateSessionUseCase {
    fun create(command: CreateSessionCommand): SessionId
}

interface FindSessionsUseCase {
    fun find(query: SessionListQuery): SessionListView
}

interface DeleteSessionUseCase {
    fun delete(generationId: GenerationId, sessionId: SessionId)
}

class SessionManagementService(
    private val port: SessionManagementPort,
    private val transactionRunner: SessionTransactionRunner,
) : CreateSessionUseCase, FindSessionsUseCase, DeleteSessionUseCase {
    override fun create(command: CreateSessionCommand): SessionId {
        require(command.endTime > command.startTime) { "Session end time must be after its start time." }
        if (!port.generationExists(command.generationId)) throw GenerationNotFoundException(command.generationId)
        if (
            command.date.dayOfWeek == DayOfWeek.SATURDAY &&
            port.activeSessionExistsOn(command.generationId, command.date)
        ) {
            throw SessionDateConflictException(command.generationId, command.date)
        }
        val zone = ZoneId.of(SESSION_ZONE_ID)
        val session = GenerationSession(
            generationId = command.generationId,
            name = command.name.trim(),
            type = command.type,
            startsAt = command.date.atTime(command.startTime).atZone(zone).toInstant(),
            endsAt = command.date.atTime(command.endTime).atZone(zone).toInstant(),
            location = SessionLocation(command.location.trim()),
        )
        return transactionRunner.required { port.insert(session) }
    }

    override fun find(query: SessionListQuery): SessionListView {
        if (!port.generationExists(query.generationId)) throw GenerationNotFoundException(query.generationId)
        val records = port.findActive(query.generationId)
        val all = records.map { it.session }
        val filtered = records.filter { query.type == null || it.session.type == query.type }
        return SessionListView(
            totalCount = filtered.size,
            allCount = all.size,
            offlineCount = all.count { it.type == SessionType.OFFLINE },
            teamCount = all.count { it.type == SessionType.TEAM },
            sessions = filtered.map(::toView),
        )
    }

    override fun delete(generationId: GenerationId, sessionId: SessionId) {
        when (val result = transactionRunner.required { port.delete(generationId, sessionId) }) {
            DeleteSessionResult.DELETED -> Unit
            DeleteSessionResult.NOT_FOUND -> throw SessionNotFoundException(sessionId)
            DeleteSessionResult.CONFLICT -> throw SessionDeleteConflictException(sessionId)
        }
    }

    private fun toView(record: SessionRecord): SessionView {
        val session = record.session
        val status = when {
            session.type == SessionType.TEAM -> SessionAttendanceStatus.NOT_APPLICABLE
            !record.attendanceStarted -> SessionAttendanceStatus.NOT_STARTED
            else -> SessionAttendanceStatus.STARTED
        }
        val counts = if (status == SessionAttendanceStatus.STARTED) {
            record.totalCount to listOf(record.presentCount, record.absentCount, record.undecidedCount)
        } else {
            0 to listOf(0, 0, 0)
        }
        return SessionView(
            sessionId = requireNotNull(session.id),
            name = session.name,
            location = session.location.name,
            date = session.startsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalDate(),
            startTime = session.startsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalTime(),
            endTime = session.endsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalTime(),
            type = session.type,
            attendanceSummary = SessionAttendanceSummary(
                status = status,
                totalCount = counts.first,
                presentCount = counts.second[0],
                absentCount = counts.second[1],
                undecidedCount = counts.second[2],
            ),
        )
    }

    private companion object {
        const val SESSION_ZONE_ID = "Asia/Seoul"
    }
}

data class SessionRecord(
    val session: GenerationSession,
    val attendanceStarted: Boolean,
    val totalCount: Int,
    val presentCount: Int,
    val absentCount: Int,
    val undecidedCount: Int,
)

enum class DeleteSessionResult {
    DELETED,
    NOT_FOUND,
    CONFLICT,
}

interface SessionManagementPort {
    fun generationExists(generationId: GenerationId): Boolean

    fun insert(session: GenerationSession): SessionId

    fun activeSessionExistsOn(generationId: GenerationId, date: LocalDate): Boolean

    fun findActive(generationId: GenerationId): List<SessionRecord>

    fun delete(generationId: GenerationId, sessionId: SessionId): DeleteSessionResult
}

interface SessionTransactionRunner {
    fun <T : Any> required(block: () -> T): T
}
