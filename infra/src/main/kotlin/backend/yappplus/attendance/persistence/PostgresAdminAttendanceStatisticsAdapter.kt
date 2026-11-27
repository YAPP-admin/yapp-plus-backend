package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.AdminAttendanceStatisticsGenerationNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMember
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMembershipNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsQueryPort
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional

@Repository
internal class PostgresAdminAttendanceStatisticsAdapter(
    private val jdbc: JdbcTemplate,
    private val scores: PostgresAttendanceScoreQueryAdapter,
) : AdminAttendanceStatisticsQueryPort {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun list(generationId: Long, position: Position?): List<AdminAttendanceStatisticsMember> = try {
        val generationNumber = requireGeneration(generationId)
        val sql = StringBuilder(
            """SELECT ms.id, u.name, ms.position FROM memberships ms
               JOIN members m ON m.id = ms.member_id JOIN users u ON u.id = ms.user_id
               WHERE ms.generation_id = ? AND m.review_status = 'APPROVED' AND u.deleted_at IS NULL
                 AND ms.status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED')""".trimIndent(),
        )
        val args = mutableListOf<Any>(generationId)
        if (position != null) {
            sql.append(" AND ms.position = ?")
            args.add(position.name)
        }
        sql.append(" ORDER BY u.name, ms.id")
        val members = jdbc.query(sql.toString(), { rs, _ ->
            MemberRow(rs.getLong(1), rs.getString(2), rs.getString(3)?.let(Position::valueOf))
        }, *args.toTypedArray())
        attachScores(members, generationId, generationNumber)
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun detail(generationId: Long, membershipId: Long): AdminAttendanceStatisticsMember = try {
        val generationNumber = requireGeneration(generationId)
        val member = jdbc.query(
            """SELECT ms.id, u.name, ms.position FROM memberships ms
               JOIN members m ON m.id = ms.member_id JOIN users u ON u.id = ms.user_id
               WHERE ms.generation_id = ? AND ms.id = ? AND m.review_status = 'APPROVED'
                 AND u.deleted_at IS NULL AND ms.status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED')""".trimIndent(),
            { rs, _ -> MemberRow(rs.getLong(1), rs.getString(2), rs.getString(3)?.let(Position::valueOf)) },
            generationId, membershipId,
        ).singleOrNull() ?: throw AdminAttendanceStatisticsMembershipNotFoundException()
        attachScores(listOf(member), generationId, generationNumber).single()
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    private fun attachScores(members: List<MemberRow>, generationId: Long, generationNumber: Int): List<AdminAttendanceStatisticsMember> {
        val snapshots = scores.adminConfirmedSnapshots(members.map { it.id }, generationId)
        return members.map { member ->
            AdminAttendanceStatisticsMember(member.id, member.name, member.position, generationNumber,
                snapshots.getValue(member.id))
        }
    }

    private fun requireGeneration(generationId: Long): Int = jdbc.query(
        "SELECT number FROM generations WHERE id = ?",
        { rs, _ -> rs.getInt(1) }, generationId,
    ).singleOrNull() ?: throw AdminAttendanceStatisticsGenerationNotFoundException()

    private data class MemberRow(val id: Long, val name: String, val position: Position?)
}
