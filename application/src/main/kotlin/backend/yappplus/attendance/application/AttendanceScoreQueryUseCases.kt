package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.user.UserId
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

class AttendanceScoreNotEligibleException : AttendanceApplicationException("Current PLAYER membership is required.")
class AttendanceScoreInconsistentException : AttendanceApplicationException("Confirmed attendance data is inconsistent.")
class AttendanceScoreGenerationNotFoundException : AttendanceApplicationException("Current generation was not found.")
class AttendanceScoreGenerationConflictException : AttendanceApplicationException("More than one active generation exists.")

data class AttendanceScoreSession(val input: AttendanceScoreInput, val storedDelta: Int?)
data class AttendanceScoreSnapshot(
    val generationIds: List<Long>,
    val eligible: Boolean,
    val sessions: List<AttendanceScoreSession>,
)

interface AttendanceScoreQueryPort {
    fun load(userId: UserId, date: LocalDate): AttendanceScoreSnapshot
}

data class MyAttendanceScore(
    val generationId: Long,
    val totalScore: Int,
    val attendanceCount: Int,
    val lateCount: Int,
    val absentCount: Int,
    val earlyLeaveCount: Int,
)

class AttendanceScoreQueryService(private val port: AttendanceScoreQueryPort, private val clock: Clock) {
    fun getMine(userId: UserId): MyAttendanceScore {
        val snapshot = port.load(userId, LocalDate.now(clock.withZone(SEOUL)))
        val generationId = when (snapshot.generationIds.size) {
            0 -> throw AttendanceScoreGenerationNotFoundException()
            1 -> snapshot.generationIds.single()
            else -> throw AttendanceScoreGenerationConflictException()
        }
        if (!snapshot.eligible) throw AttendanceScoreNotEligibleException()
        var delta = 0L
        var attendance = 0
        var late = 0
        var absent = 0
        var early = 0
        snapshot.sessions.forEach { session ->
            val result = AttendanceScore.result(session.input)
            val stored = session.storedDelta ?: throw AttendanceScoreInconsistentException()
            if (result.delta != stored) throw AttendanceScoreInconsistentException()
            delta += stored
            attendance += result.attendanceCount
            late += result.lateCount
            absent += result.absentCount
            early += result.earlyLeaveCount
        }
        val total = (100L + delta).coerceAtLeast(0)
        if (total > Int.MAX_VALUE) throw AttendanceScoreInconsistentException()
        return MyAttendanceScore(generationId, total.toInt(), attendance, late, absent, early)
    }

    private companion object { val SEOUL: ZoneId = ZoneId.of("Asia/Seoul") }
}
