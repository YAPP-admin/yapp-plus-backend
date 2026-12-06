package backend.yappplus.user.persistence

import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserProfileMembership
import backend.yappplus.user.application.UserProfileQueryPort
import backend.yappplus.user.application.UserProfileTeam
import backend.yappplus.user.application.UserProfileRecord
import backend.yappplus.user.application.UserProfileUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

@Repository
internal class JdbcUserProfileQueryAdapter(private val jdbc: JdbcTemplate) : UserProfileQueryPort {
    @Transactional(readOnly = true)
    override fun find(userId: UserId): UserProfileRecord? = try {
        val rows = jdbc.query(
            """SELECT u.id AS user_id, u.name,
                      EXISTS (SELECT 1 FROM memberships past WHERE past.user_id = u.id) AS has_memberships,
                      EXISTS (SELECT 1 FROM memberships current_ms WHERE current_ms.user_id = u.id
                          AND current_ms.status <> 'WITHDRAWN') AS has_nonwithdrawn_membership,
                      g.id AS generation_id, g.number AS generation_number,
                      g.activity_started_at, g.activity_ended_at, ms.status, ms.position, t.id AS team_id, t.name AS team_name
               FROM users u
               LEFT JOIN members m ON m.user_id = u.id
               LEFT JOIN memberships ms ON ms.user_id = u.id AND ms.status <> 'WITHDRAWN'
                   AND (m.id IS NULL OR m.review_status = 'APPROVED')
               LEFT JOIN generations g ON g.id = ms.generation_id
               LEFT JOIN teams t ON t.id = ms.team_id AND t.generation_id = ms.generation_id AND t.deleted_at IS NULL
               WHERE u.id = ? AND u.deleted_at IS NULL
               ORDER BY g.number DESC NULLS LAST""".trimIndent(),
            { rs, _ ->
                val generationId = (rs.getObject("generation_id") as? Number)?.toLong()
                val membership = generationId?.let {
                    UserProfileMembership(
                        generationId = it,
                        generationNumber = rs.getInt("generation_number"),
                        activityStartedAt = rs.getDate("activity_started_at").toLocalDate(),
                        activityEndedAt = rs.getDate("activity_ended_at").toLocalDate(),
                        status = MembershipStatus.valueOf(rs.getString("status")),
                        position = rs.getString("position")?.let(Position::valueOf),
                        team = (rs.getObject("team_id") as? Number)?.toLong()?.let { teamId ->
                            UserProfileTeam(teamId, rs.getString("team_name"))
                        },
                    )
                }
                UserRow(rs.getLong("user_id"), rs.getString("name"),
                    rs.getBoolean("has_memberships") && !rs.getBoolean("has_nonwithdrawn_membership"), membership)
            },
            userId.value,
        )
        rows.firstOrNull()?.let { first ->
            UserProfileRecord(first.userId, first.name, rows.mapNotNull(UserRow::membership), first.allMembershipsWithdrawn)
        }
    } catch (error: DataAccessException) {
        throw UserProfileUnavailableException(error)
    }

    private data class UserRow(val userId: Long, val name: String, val allMembershipsWithdrawn: Boolean,
        val membership: UserProfileMembership?)
}
