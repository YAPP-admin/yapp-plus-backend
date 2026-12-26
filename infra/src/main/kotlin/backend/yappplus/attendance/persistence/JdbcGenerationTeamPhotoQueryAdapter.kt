package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.GenerationTeamPhotoQueryPort
import backend.yappplus.attendance.application.GenerationTeamPhotoRecord
import backend.yappplus.attendance.application.GenerationTeamPhotoSession
import backend.yappplus.attendance.application.TeamPhotoNotEligibleException
import backend.yappplus.attendance.application.TeamPhotoStorageException
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@Repository
internal class JdbcGenerationTeamPhotoQueryAdapter(private val jdbc: JdbcTemplate) : GenerationTeamPhotoQueryPort {
    override fun find(generationId: Long, userId: UserId, today: LocalDate, now: Instant): List<GenerationTeamPhotoSession> = try {
        val rows = jdbc.query(
            """
            SELECT s.id AS session_id, s.name AS title, s.starts_at,
                   p.id AS photo_id, t.id AS team_id, t.name AS team_name,
                   p.decision_at, p.uploaded_at, p.image_key, p.object_version_id,
                   p.deleted_at IS NOT NULL AS image_deleted
            FROM generations g
            LEFT JOIN sessions s ON s.generation_id = g.id AND s.session_type = 'TEAM'
                AND s.starts_at <= ? AND s.deleted_at IS NULL
            LEFT JOIN team_attendance_photos p ON p.session_id = s.id AND p.generation_id = g.id
                AND p.status = 'APPROVED' AND p.decision_by_staff_id IS NOT NULL
                AND NOT p.automatically_approved
            LEFT JOIN teams t ON t.id = p.team_id AND t.generation_id = g.id
            WHERE g.id = ? AND ? BETWEEN g.activity_started_at AND g.activity_ended_at
                AND EXISTS (
                    SELECT 1 FROM memberships ms
                    JOIN users u ON u.id = ms.user_id AND u.deleted_at IS NULL
                    JOIN members m ON m.user_id = u.id AND m.review_status = 'APPROVED'
                    WHERE ms.generation_id = g.id AND ms.user_id = ? AND ms.status IN ('PLAYER', 'STAFF')
                )
            ORDER BY s.starts_at DESC, s.id DESC, p.decision_at DESC NULLS LAST, p.id DESC
            """.trimIndent(),
            { rs, _ ->
                rs.getObject("session_id", Long::class.javaObjectType)?.let { sessionId ->
                    val photo = rs.getObject("team_id", Long::class.javaObjectType)?.let { teamId ->
                        GenerationTeamPhotoRecord(
                            rs.getLong("photo_id"), teamId, rs.getString("team_name"),
                            rs.getTimestamp("decision_at")?.toInstant(), rs.getTimestamp("uploaded_at").toInstant(),
                            rs.getString("image_key"), rs.getString("object_version_id"), rs.getBoolean("image_deleted"),
                        )
                    }
                    SessionRow(sessionId, rs.getString("title"), rs.getTimestamp("starts_at").toInstant(), photo)
                }
            },
            Timestamp.from(now), generationId, today, userId.value,
        )
        if (rows.isEmpty()) throw TeamPhotoNotEligibleException()
        rows.filterNotNull().groupBy { it.sessionId }.values.map { sessionRows ->
            val session = sessionRows.first()
            GenerationTeamPhotoSession(session.sessionId, session.title, session.startsAt, sessionRows.mapNotNull { it.photo })
        }
    } catch (failure: DataAccessException) {
        throw TeamPhotoStorageException(failure)
    }

    private data class SessionRow(
        val sessionId: Long,
        val title: String,
        val startsAt: Instant,
        val photo: GenerationTeamPhotoRecord?,
    )
}
