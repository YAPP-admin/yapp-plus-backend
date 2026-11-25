package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.DayOfWeek
import java.time.ZoneId
import java.math.BigDecimal
import java.math.RoundingMode

data class CreateSessionCommand(
    val generationId: GenerationId,
    val name: String,
    val location: String?,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
)

data class UpdateSessionCommand(
    val generationId: GenerationId,
    val sessionId: SessionId,
    val name: String,
    val location: String?,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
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
    val lateCount: Int,
    val reportCount: Int,
)

enum class SessionAttendanceStatus {
    NOT_STARTED,
    STARTED,
}

data class SessionView(
    val sessionId: SessionId,
    val name: String,
    val location: String?,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val attendanceSummary: SessionAttendanceSummary,
    val roadAddress: String? = null,
    val latitude: BigDecimal? = null,
    val longitude: BigDecimal? = null,
    val detailAddress: String? = null,
    val attendanceClosedAt: Instant? = null,
)

data class SessionListView(
    val totalCount: Int,
    val allCount: Int,
    val regularCount: Int,
    val teamCount: Int,
    val sessions: List<SessionView>,
)

interface CreateSessionUseCase {
    fun create(command: CreateSessionCommand): SessionId
}

interface UpdateSessionUseCase {
    fun update(command: UpdateSessionCommand)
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
) : CreateSessionUseCase, UpdateSessionUseCase, FindSessionsUseCase, DeleteSessionUseCase {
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
            location = toLocation(command.type, command.location, command.roadAddress, command.latitude,
                command.longitude, command.detailAddress),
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
            regularCount = all.count { it.type == SessionType.REGULAR },
            teamCount = all.count { it.type == SessionType.TEAM },
            sessions = filtered.map(::toView),
        )
    }

    override fun update(command: UpdateSessionCommand) {
        require(command.endTime > command.startTime) { "Session end time must be after its start time." }
        val zone = ZoneId.of(SESSION_ZONE_ID)
        val session = GenerationSession(
            id = command.sessionId,
            generationId = command.generationId,
            name = command.name.trim(),
            type = command.type,
            startsAt = command.date.atTime(command.startTime).atZone(zone).toInstant(),
            endsAt = command.date.atTime(command.endTime).atZone(zone).toInstant(),
            location = toLocation(command.type, command.location, command.roadAddress, command.latitude,
                command.longitude, command.detailAddress),
        )
        when (transactionRunner.required { port.update(session) }) {
            UpdateSessionResult.UPDATED -> Unit
            UpdateSessionResult.NOT_FOUND -> throw SessionNotFoundException(command.sessionId)
            UpdateSessionResult.CONFLICT -> throw SessionUpdateConflictException(command.sessionId)
        }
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
        val started = when (session.type) {
            SessionType.REGULAR -> record.attendanceCodeIssued
            SessionType.TEAM -> record.hasProcessedAttendance
        }
        val status = if (started) SessionAttendanceStatus.STARTED else SessionAttendanceStatus.NOT_STARTED
        return SessionView(
            sessionId = requireNotNull(session.id),
            name = session.name,
            location = session.location?.name,
            roadAddress = session.location?.roadAddress,
            latitude = session.location?.latitude,
            longitude = session.location?.longitude,
            detailAddress = session.location?.detailAddress,
            date = session.startsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalDate(),
            startTime = session.startsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalTime(),
            endTime = session.endsAt.atZone(ZoneId.of(SESSION_ZONE_ID)).toLocalTime(),
            type = session.type,
            attendanceClosedAt = session.attendanceClosedAt,
            attendanceSummary = SessionAttendanceSummary(
                status = status,
                totalCount = record.totalCount,
                presentCount = record.presentCount,
                absentCount = record.absentCount,
                undecidedCount = record.undecidedCount,
                lateCount = record.lateCount,
                reportCount = record.reportCount,
            ),
        )
    }

    private fun toLocation(
        type: SessionType,
        name: String?,
        roadAddress: String?,
        latitude: BigDecimal?,
        longitude: BigDecimal?,
        detailAddress: String?,
    ): SessionLocation? {
        if (type == SessionType.TEAM) {
            require(name == null && roadAddress == null && latitude == null && longitude == null && detailAddress == null) {
                "Team sessions must not have a location."
            }
            return null
        }
        require(roadAddress != null && latitude != null && longitude != null) {
            "Regular sessions require a road address and coordinates."
        }
        require(latitude.abs() <= BigDecimal("90") && longitude.abs() <= BigDecimal("180")) {
            "Session coordinates are outside the valid range."
        }
        return SessionLocation(
            name = requireNotNull(name).trim(),
            roadAddress = roadAddress.trim(),
            latitude = latitude.setScale(7, RoundingMode.HALF_UP),
            longitude = longitude.setScale(7, RoundingMode.HALF_UP),
            detailAddress = detailAddress?.trim(),
        )
    }

    private companion object {
        const val SESSION_ZONE_ID = "Asia/Seoul"
    }
}

data class SessionRecord(
    val session: GenerationSession,
    val attendanceCodeIssued: Boolean,
    val hasProcessedAttendance: Boolean,
    val totalCount: Int,
    val presentCount: Int,
    val absentCount: Int,
    val undecidedCount: Int,
    val lateCount: Int,
    val reportCount: Int,
)

enum class DeleteSessionResult {
    DELETED,
    NOT_FOUND,
    CONFLICT,
}

enum class UpdateSessionResult {
    UPDATED,
    NOT_FOUND,
    CONFLICT,
}

interface SessionManagementPort {
    fun generationExists(generationId: GenerationId): Boolean

    fun insert(session: GenerationSession): SessionId

    fun update(session: GenerationSession): UpdateSessionResult

    fun activeSessionExistsOn(generationId: GenerationId, date: LocalDate): Boolean

    fun findActive(generationId: GenerationId): List<SessionRecord>

    fun delete(generationId: GenerationId, sessionId: SessionId): DeleteSessionResult
}

interface SessionTransactionRunner {
    fun <T : Any> required(block: () -> T): T
}
