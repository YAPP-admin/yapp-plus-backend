package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.*
import backend.yappplus.user.UserId
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class JdbcUserTeamQueryAdapter(private val jdbc: JdbcTemplate) : UserTeamPhotoQueryPort, UserTeamMembersQueryPort, TeamPhotoProgressQueryPort {
    override fun find(sessionId: Long, userId: UserId): UserTeamPhotoRecord? = try {
        val result = jdbc.query(
            """
            SELECT s.session_type, m.status AS member_status, m.team_id AS current_team_id,
                   account.id IS NOT NULL AS active_user,
                   EXISTS (SELECT 1 FROM team_attendance_photos existing
                           WHERE existing.session_id = s.id AND existing.team_id = m.team_id
                             AND existing.status <> 'REPLACED') AS current_team_submitted,
                   photo.*
            FROM sessions s
            LEFT JOIN users account ON account.id = ? AND account.deleted_at IS NULL
            LEFT JOIN memberships m ON m.user_id = account.id AND m.generation_id = s.generation_id
            LEFT JOIN LATERAL (
                SELECT latest.id AS photo_id, latest.team_id, t.name AS team_name, latest.status AS photo_status,
                       latest.uploaded_at, latest.submitted_at, uploader.user_id AS uploader_user_id,
                       CASE WHEN u.deleted_at IS NULL THEN u.name ELSE NULL END AS uploader_name, latest.image_key, latest.object_version_id,
                       latest.deleted_at IS NOT NULL AS image_deleted, self.selected AS selected_me,
                       CASE WHEN latest.status = 'REJECTED' THEN latest.decision_reason ELSE NULL END AS rejection_reason,
                       (SELECT COUNT(*)::int FROM team_attendance_photo_members selected
                        WHERE selected.photo_id = latest.id AND selected.selected) AS selected_count
                FROM (
                    SELECT DISTINCT ON (p.team_id) p.* FROM team_attendance_photos p
                    WHERE p.session_id = s.id AND p.generation_id = s.generation_id AND p.status <> 'REPLACED'
                    ORDER BY p.team_id, p.submitted_at DESC, p.id DESC
                ) latest
                JOIN team_attendance_photo_members self ON self.photo_id = latest.id AND self.membership_id = m.id
                JOIN teams t ON t.id = latest.team_id
                JOIN memberships uploader ON uploader.id = latest.uploader_membership_id
                JOIN users u ON u.id = uploader.user_id
                ORDER BY latest.submitted_at DESC, latest.id DESC LIMIT 1
            ) photo ON TRUE
            WHERE s.id = ? AND s.deleted_at IS NULL
            """.trimIndent(),
            { rs, _ ->
                if (rs.getString("session_type") != "TEAM") throw TeamPhotoUnavailableException("A TEAM session is required.")
                if (!rs.getBoolean("active_user") || rs.getString("member_status") != "PLAYER") throw TeamPhotoNotEligibleException()
                if (rs.getObject("photo_id") == null) {
                    if (rs.getObject("current_team_id") == null || rs.getBoolean("current_team_submitted")) throw TeamPhotoNotEligibleException()
                    null
                } else UserTeamPhotoRecord(
                    rs.getLong("photo_id"), rs.getLong("team_id"), rs.getString("team_name"),
                    UserTeamPhotoStatus.valueOf(rs.getString("photo_status")),
                    rs.getTimestamp("uploaded_at").toInstant(), rs.getTimestamp("submitted_at").toInstant(),
                    rs.getLong("uploader_user_id"), rs.getString("uploader_name"), rs.getInt("selected_count"),
                    rs.getString("image_key"), rs.getString("object_version_id"), rs.getBoolean("image_deleted"),
                    rs.getString("rejection_reason"), rs.getBoolean("selected_me"),
                )
            }, userId.value, sessionId,
        )
        if (result.isEmpty()) throw TeamPhotoNotFoundException()
        result.single()
    } catch (failure: DataAccessException) {
        throw TeamPhotoStorageException(failure)
    }

    override fun findTeams(sessionId: Long, viewer: UserId): List<TeamPhotoProgress> = try {
        val rows = jdbc.query(
            """
            SELECT self.id IS NOT NULL AS eligible, t.id AS team_id, t.name AS team_name,
                   photo.id IS NOT NULL AS approved, uploader.position
            FROM sessions s
            LEFT JOIN users viewer ON viewer.id = ? AND viewer.deleted_at IS NULL
            LEFT JOIN memberships self ON self.user_id = viewer.id AND self.generation_id = s.generation_id
                AND self.status IN ('PLAYER', 'STAFF')
            LEFT JOIN teams t ON self.id IS NOT NULL AND t.generation_id = s.generation_id AND t.deleted_at IS NULL
            LEFT JOIN team_attendance_photos photo ON photo.session_id = s.id AND photo.generation_id = s.generation_id
                AND photo.team_id = t.id AND photo.status = 'APPROVED'
            LEFT JOIN memberships uploader ON uploader.id = photo.uploader_membership_id
                AND uploader.generation_id = s.generation_id
            WHERE s.id = ? AND s.session_type = 'TEAM' AND s.deleted_at IS NULL
            ORDER BY t.id
            """.trimIndent(),
            { rs, _ ->
                if (!rs.getBoolean("eligible")) throw TeamPhotoProgressNotEligibleException()
                if (rs.getObject("team_id") == null) null else TeamPhotoProgress(
                    teamId = rs.getLong("team_id"),
                    teamName = rs.getString("team_name"),
                    approved = rs.getBoolean("approved"),
                    uploaderPosition = rs.getString("position")?.let(Position::valueOf),
                )
            }, viewer.value, sessionId,
        )
        if (rows.isEmpty()) throw TeamPhotoNotFoundException()
        rows.filterNotNull()
    } catch (failure: DataAccessException) {
        throw AttendancePersistenceException(failure)
    }

    override fun findMembers(sessionId: Long, userId: UserId): UserTeamMembersView = try {
        val rows = jdbc.query(
            """
            SELECT s.session_type, self.status AS self_status, t.id AS team_id, t.name AS team_name,
                   member.id AS membership_id, account.id AS user_id, account.name, member.position
            FROM sessions s
            LEFT JOIN users viewer ON viewer.id = ? AND viewer.deleted_at IS NULL
            LEFT JOIN memberships self ON self.user_id = viewer.id AND self.generation_id = s.generation_id
            LEFT JOIN teams t ON t.id = self.team_id AND t.generation_id = s.generation_id AND t.deleted_at IS NULL
            LEFT JOIN memberships member ON member.team_id = t.id AND member.generation_id = s.generation_id AND member.status = 'PLAYER'
            LEFT JOIN users account ON account.id = member.user_id AND account.deleted_at IS NULL
            WHERE s.id = ? AND s.deleted_at IS NULL
            ORDER BY member.id
            """.trimIndent(),
            { rs, _ ->
                if (rs.getString("session_type") != "TEAM") throw TeamPhotoUnavailableException("A TEAM session is required.")
                if (rs.getString("self_status") != "PLAYER" || rs.getObject("team_id") == null) throw TeamPhotoNotEligibleException()
                val member = if (rs.getObject("user_id") == null) null else UserTeamMemberView(
                    rs.getLong("membership_id"), rs.getLong("user_id"), rs.getString("name"),
                    rs.getString("position")?.let(Position::valueOf),
                )
                Triple(rs.getLong("team_id"), rs.getString("team_name"), member)
            }, userId.value, sessionId,
        )
        if (rows.isEmpty()) throw TeamPhotoNotFoundException()
        UserTeamMembersView(rows.first().first, rows.first().second, rows.mapNotNull { it.third })
    } catch (failure: DataAccessException) {
        throw TeamPhotoStorageException(failure)
    }

}
