package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.*
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class JdbcUserTeamQueryAdapter(private val jdbc: JdbcTemplate) : UserTeamPhotoQueryPort {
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
                       latest.deleted_at IS NOT NULL AS image_deleted,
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
                )
            }, userId.value, sessionId,
        )
        if (result.isEmpty()) throw TeamPhotoNotFoundException()
        result.single()
    } catch (failure: DataAccessException) {
        throw TeamPhotoStorageException(failure)
    }
}
