package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.TeamPhotoNotEligibleException
import backend.yappplus.attendance.application.TeamPhotoNotFoundException
import backend.yappplus.attendance.application.TeamPhotoStorageException
import backend.yappplus.attendance.application.TeamPhotoUnavailableException
import backend.yappplus.attendance.application.WeeklyTeamPhoto
import backend.yappplus.attendance.application.WeeklyTeamPhotoFeed
import backend.yappplus.attendance.application.WeeklyTeamPhotoFeedPort
import backend.yappplus.attendance.application.WeeklyTeamPhotoUploader
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId

@Repository
internal class JdbcWeeklyTeamPhotoFeedAdapter(private val jdbc: JdbcTemplate) : WeeklyTeamPhotoFeedPort {
    override fun read(sessionId: Long, userId: UserId, now: Instant): WeeklyTeamPhotoFeed = try {
        val today = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
        jdbc.query(
            """
            SELECT s.name AS session_title, s.session_type, viewer.status AS viewer_status, photo.*
            FROM sessions s
            JOIN generations g ON g.id = s.generation_id
            LEFT JOIN users account ON account.id = ? AND account.deleted_at IS NULL
            LEFT JOIN memberships viewer ON viewer.user_id = account.id AND viewer.generation_id = g.id
            LEFT JOIN LATERAL (
                SELECT p.id AS photo_id, p.team_id, t.name AS team_name, uploader.id AS uploader_id,
                       uploader.name AS uploader_name, member.position AS uploader_position, p.uploaded_at,
                       p.image_key, p.object_version_id, p.deleted_at IS NOT NULL AS image_deleted,
                       counts.attended_count, counts.team_member_count
                FROM team_attendance_photos p
                JOIN teams t ON t.id = p.team_id
                JOIN memberships member ON member.id = p.uploader_membership_id
                LEFT JOIN users uploader ON uploader.id = member.user_id AND uploader.deleted_at IS NULL
                CROSS JOIN LATERAL (
                    SELECT COUNT(*)::int AS team_member_count,
                           COUNT(*) FILTER (WHERE COALESCE(ar.staff_override_status, ar.presence_status)
                               IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR',
                                   'EARLY_LEAVE', 'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR'))::int AS attended_count
                    FROM team_attendance_photo_members pm
                    LEFT JOIN attendance_records ar ON ar.session_id = s.id AND ar.membership_id = pm.membership_id
                    WHERE pm.photo_id = p.id
                ) counts
                WHERE p.session_id = s.id AND p.generation_id = g.id
                  AND p.status = 'APPROVED' AND p.decision_by_staff_id IS NOT NULL AND NOT p.automatically_approved
                  AND s.session_type = 'TEAM' AND viewer.status IN ('PLAYER', 'STAFF')
            ) photo ON TRUE
            WHERE s.id = ? AND s.deleted_at IS NULL AND s.starts_at <= ?
              AND ? BETWEEN g.activity_started_at AND g.activity_ended_at
            ORDER BY photo.uploaded_at DESC, photo.photo_id DESC
            """.trimIndent(),
            ResultSetExtractor { rs ->
                if (!rs.next()) throw TeamPhotoNotFoundException()
                if (rs.getString("viewer_status") !in setOf("PLAYER", "STAFF")) throw TeamPhotoNotEligibleException()
                if (rs.getString("session_type") != "TEAM") throw TeamPhotoUnavailableException("A TEAM session is required.")
                val title = rs.getString("session_title")
                val photos = buildList {
                    do {
                        if (rs.getObject("photo_id") == null) break
                        val uploader = rs.getObject("uploader_id")?.let {
                            WeeklyTeamPhotoUploader(rs.getLong("uploader_id"), rs.getString("uploader_name"),
                                rs.getString("uploader_position")?.let(Position::valueOf))
                        }
                        add(WeeklyTeamPhoto(
                            rs.getLong("photo_id"), rs.getLong("team_id"), rs.getString("team_name"), uploader,
                            rs.getTimestamp("uploaded_at").toInstant(), rs.getInt("attended_count"), rs.getInt("team_member_count"),
                            rs.getString("image_key"), rs.getString("object_version_id"), rs.getBoolean("image_deleted"),
                        ))
                    } while (rs.next())
                }
                WeeklyTeamPhotoFeed(title, photos)
            },
            userId.value, sessionId, Timestamp.from(now), today,
        )!!
    } catch (failure: DataAccessException) {
        throw TeamPhotoStorageException(failure)
    }
}
