package backend.yappplus.attendance.application

import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScoreIncidentType
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.user.Position
import java.time.Instant

class AdminAttendanceStatisticsGenerationNotFoundException : AttendanceApplicationException("Generation was not found.")
class AdminAttendanceStatisticsMembershipNotFoundException : AttendanceApplicationException("Membership was not found.")

data class AdminConfirmedAttendanceSession(
    val sessionId: Long,
    val sessionName: String,
    val startsAt: Instant,
    val input: AttendanceScoreInput,
    val storedDelta: Int?,
)

data class AdminConfirmedAttendanceSnapshot(
    val everPlayer: Boolean,
    val sessions: List<AdminConfirmedAttendanceSession>,
)

data class AdminAttendanceStatisticsMember(
    val membershipId: Long,
    val name: String,
    val position: Position?,
    val generationNumber: Int,
    val attendance: AdminConfirmedAttendanceSnapshot,
)

interface AdminAttendanceStatisticsQueryPort {
    fun list(generationId: Long, position: Position?): List<AdminAttendanceStatisticsMember>
    fun detail(generationId: Long, membershipId: Long): AdminAttendanceStatisticsMember
}

data class AdminAttendanceDeduction(
    val sessionId: Long,
    val sessionName: String,
    val status: AttendanceScoreIncidentType,
    val delta: Int,
    val checkedInAt: Instant?,
    val earlyLeaveAt: Instant?,
)

data class AdminAttendanceStatisticsRow(
    val membershipId: Long,
    val name: String,
    val generationNumber: Int,
    val position: Position?,
    val totalScore: Int?,
    val attendanceCount: Int,
    val lateCount: Int,
    val absentCount: Int,
    val earlyLeaveCount: Int,
)

data class AdminAttendanceStatisticsDetail(
    val membershipId: Long,
    val name: String,
    val generationNumber: Int,
    val position: Position?,
    val totalScore: Int?,
    val deductions: List<AdminAttendanceDeduction>,
)

/** Both Staff statistics and the member management score projection use this policy. */
object AdminConfirmedAttendanceCalculator {
    data class Result(
        val totalScore: Int?,
        val attendanceCount: Int,
        val lateCount: Int,
        val absentCount: Int,
        val earlyLeaveCount: Int,
        val deductions: List<AdminAttendanceDeduction>,
    )

    fun calculate(snapshot: AdminConfirmedAttendanceSnapshot): Result {
        if (!snapshot.everPlayer) {
            if (snapshot.sessions.isNotEmpty()) throw AttendanceScoreInconsistentException()
            return Result(null, 0, 0, 0, 0, emptyList())
        }
        var rawScore = 100L
        var attendanceCount = 0
        var lateCount = 0
        var absentCount = 0
        var earlyLeaveCount = 0
        val deductions = mutableListOf<AdminAttendanceDeduction>()
        snapshot.sessions.sortedWith(compareBy<AdminConfirmedAttendanceSession> { it.startsAt }.thenBy { it.sessionId })
            .forEach { session ->
                val evaluation = AttendanceScore.evaluate(session.input)
                val delta = evaluation.result.delta ?: throw AttendanceScoreInconsistentException()
                if (delta != session.storedDelta || evaluation.incidents.sumOf { it.delta } != delta) {
                    throw AttendanceScoreInconsistentException()
                }
                rawScore += delta
                attendanceCount += evaluation.result.attendanceCount
                lateCount += evaluation.result.lateCount
                absentCount += evaluation.result.absentCount
                earlyLeaveCount += evaluation.result.earlyLeaveCount
                evaluation.incidents.forEach { incident ->
                    deductions += AdminAttendanceDeduction(
                        session.sessionId, session.sessionName, incident.type, incident.delta,
                        session.input.checkedInAt.takeUnless { incident.type == AttendanceScoreIncidentType.ABSENT },
                        session.input.earlyLeaveAt,
                    )
                }
            }
        val total = rawScore.coerceAtLeast(0)
        if (total > Int.MAX_VALUE) throw AttendanceScoreInconsistentException()
        return Result(total.toInt(), attendanceCount, lateCount, absentCount, earlyLeaveCount, deductions)
    }
}

class AdminAttendanceStatisticsService(private val port: AdminAttendanceStatisticsQueryPort) {
    fun list(generationId: Long, position: Position?): List<AdminAttendanceStatisticsRow> =
        port.list(generationId, position).map { member ->
            val score = AdminConfirmedAttendanceCalculator.calculate(member.attendance)
            AdminAttendanceStatisticsRow(member.membershipId, member.name, member.generationNumber, member.position,
                score.totalScore, score.attendanceCount, score.lateCount, score.absentCount, score.earlyLeaveCount)
        }

    fun detail(generationId: Long, membershipId: Long): AdminAttendanceStatisticsDetail =
        port.detail(generationId, membershipId).let { member ->
            val score = AdminConfirmedAttendanceCalculator.calculate(member.attendance)
            AdminAttendanceStatisticsDetail(member.membershipId, member.name, member.generationNumber, member.position,
                score.totalScore, score.deductions)
        }
}
