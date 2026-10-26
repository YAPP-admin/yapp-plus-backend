package backend.yappplus.user.persistence

import backend.yappplus.user.UserId
import backend.yappplus.user.application.RetainedHistoryEntry
import backend.yappplus.user.application.RetainedHistoryPort
import backend.yappplus.user.application.RetainedHistoryUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class JdbcRetainedHistoryAdapter(
    private val jdbc: JdbcTemplate,
    private val named: NamedParameterJdbcTemplate,
) : RetainedHistoryPort {
    override fun exists(userId: UserId): Boolean = storageCall {
        jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE id = ?)", Boolean::class.java, userId.value) == true
    }

    override fun find(userId: UserId, offset: Int, limit: Int): List<RetainedHistoryEntry> = storageCall {
        named.query(
            HISTORY_SQL,
            mapOf("userId" to userId.value, "offset" to offset, "limit" to limit),
        ) { rs, _ ->
            RetainedHistoryEntry(rs.getString("source_type"), rs.getLong("source_id"), rs.getTimestamp("occurred_at").toInstant(), rs.getString("reason"))
        }
    }

    private fun <T> storageCall(block: () -> T): T = try {
        block()
    } catch (exception: DataAccessException) {
        throw RetainedHistoryUnavailableException(exception)
    }

    private companion object {
        val HISTORY_SQL = """
            WITH history AS (
                SELECT 'MEMBER_REVIEW' AS source_type, h.id AS source_id, h.created_at AS occurred_at, h.rejection_reason AS reason
                  FROM member_review_histories h JOIN members m ON m.id = h.member_id
                 WHERE m.user_id = :userId AND h.rejection_reason IS NOT NULL
                UNION ALL
                SELECT 'MEMBER_REJECTION', m.id, m.reviewed_at, m.rejection_reason
                  FROM members m WHERE m.user_id = :userId AND m.rejection_reason IS NOT NULL
                UNION ALL
                SELECT 'APPLICATION_REJECTION', a.id, COALESCE(a.reviewed_at, a.submitted_at), a.rejection_reason
                  FROM membership_applications a WHERE a.user_id = :userId AND a.rejection_reason IS NOT NULL
                UNION ALL
                SELECT 'MEMBERSHIP_STATUS', h.id, h.changed_at, h.reason
                  FROM membership_status_histories h JOIN memberships m ON m.id = h.membership_id
                 WHERE m.user_id = :userId AND h.reason IS NOT NULL
                UNION ALL
                SELECT 'ATTENDANCE_SUBMISSION', s.id, s.submitted_at, s.reason
                  FROM attendance_report_submissions s JOIN memberships m ON m.id = s.membership_id
                 WHERE m.user_id = :userId AND s.reason IS NOT NULL
                UNION ALL
                SELECT 'ATTENDANCE_REPORT', i.id, r.submitted_at, i.reason
                  FROM attendance_report_items i JOIN attendance_reports r ON r.id = i.attendance_report_id
                  JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId
                UNION ALL
                SELECT 'ATTENDANCE_REPORT_CHANGE', h.id, h.changed_at, h.change_reason
                  FROM attendance_report_histories h JOIN attendance_reports r ON r.id = h.attendance_report_id
                  JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId
                UNION ALL
                SELECT 'ATTENDANCE_REPORT_HISTORY_ITEM', i.id, h.changed_at, i.reason
                  FROM attendance_report_history_items i JOIN attendance_report_histories h ON h.id = i.attendance_report_history_id
                  JOIN attendance_reports r ON r.id = h.attendance_report_id JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId
                UNION ALL
                SELECT 'ATTENDANCE_EXCUSE', r.id, r.updated_at, r.excused_absence_reason
                  FROM attendance_records r JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId AND r.excused_absence_reason IS NOT NULL
                UNION ALL
                SELECT 'ATTENDANCE_OVERRIDE', r.id, r.updated_at, r.staff_override_reason
                  FROM attendance_records r JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId AND r.staff_override_reason IS NOT NULL
                UNION ALL
                SELECT 'ATTENDANCE_HISTORY', h.id, h.changed_at, h.change_reason
                  FROM attendance_record_histories h JOIN attendance_records r ON r.id = h.attendance_record_id
                  JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId
                UNION ALL
                SELECT 'ATTENDANCE_HISTORY_EXCUSE', h.id, h.changed_at, h.excused_absence_reason
                  FROM attendance_record_histories h JOIN attendance_records r ON r.id = h.attendance_record_id
                  JOIN memberships m ON m.id = r.membership_id
                 WHERE m.user_id = :userId AND h.excused_absence_reason IS NOT NULL
                UNION ALL
                SELECT 'TEAM_PHOTO_DECISION', p.id, p.decision_at, p.decision_reason
                  FROM team_attendance_photos p
                 WHERE p.decision_reason IS NOT NULL AND EXISTS (
                    SELECT 1 FROM team_attendance_photo_members pm JOIN memberships m ON m.id = pm.membership_id
                     WHERE pm.photo_id = p.id AND m.user_id = :userId
                 )
            )
            SELECT source_type, source_id, occurred_at, reason FROM history
             WHERE occurred_at IS NOT NULL
             ORDER BY occurred_at DESC, source_type, source_id DESC
             LIMIT :limit OFFSET :offset
        """.trimIndent()
    }
}
