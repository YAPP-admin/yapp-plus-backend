package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.attendance.application.AdminAttendanceDetailQueryPort
import backend.yappplus.attendance.application.AttendanceDetailCursor
import backend.yappplus.attendance.application.AttendanceDetailEvent
import backend.yappplus.attendance.application.AttendanceDetailEventType
import backend.yappplus.attendance.application.AttendanceDetailLatestReport
import backend.yappplus.attendance.application.AttendanceDetailSnapshot
import backend.yappplus.attendance.application.AttendanceDetailSummary
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.sql.Timestamp

@Repository
internal class PostgresAdminAttendanceDetailAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) : AdminAttendanceDetailQueryPort {
    private val readTransaction = TransactionTemplate(transactionManager).apply {
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
        isReadOnly = true
    }

    override fun find(generationId: Long, sessionId: Long, membershipId: Long,
                      cursor: AttendanceDetailCursor?, limit: Int): AttendanceDetailSnapshot? = try {
        readTransaction.execute {
            val summary = jdbc.query(
                """SELECT m.id AS membership_id,u.name,m.position,ar.presence_status,ar.badge_verified_at,ar.staff_selected_statuses,ar.staff_selected_selections,ar.staff_override_at,
                          s.starts_at,s.ends_at,s.attendance_closed_at,
                          r.report_type,r.reason,r.submitted_at,r.report_types
                   FROM memberships m JOIN users u ON u.id=m.user_id AND u.deleted_at IS NULL
                   JOIN sessions s ON s.id=? AND s.generation_id=m.generation_id AND s.deleted_at IS NULL
                   LEFT JOIN attendance_records ar ON ar.session_id=s.id AND ar.membership_id=m.id
                   LEFT JOIN LATERAL (
                       SELECT x.report_type, x.reason, x.submitted_at,
                           CASE WHEN x.bundle_revision_id IS NULL THEN ARRAY[x.report_type] ELSE ARRAY(
                               SELECT y.report_type FROM attendance_report_submissions y
                               WHERE y.bundle_revision_id = x.bundle_revision_id ORDER BY y.id
                           ) END AS report_types FROM active_attendance_report_submissions x
                       WHERE x.session_id=s.id AND x.membership_id=m.id
                       ORDER BY submitted_at DESC,id DESC LIMIT 1
                   ) r ON TRUE
                   WHERE m.id=? AND m.generation_id=?
                     AND m.status IN ('PLAYER','OB','COMPLETED_MEMBER','DEFERRED','STAFF')""",
                { rs, _ -> summary(rs) }, sessionId, membershipId, generationId,
            ).singleOrNull() ?: return@execute null

            val rows = jdbc.query(
                """SELECT e.id,e.event_type,e.occurred_at,e.legacy,e.actor_staff_id,e.previous_status,e.next_status,
                          e.checked_in_at,e.early_leave_at,e.badge_distributed,e.photo_id,e.photo_decision,
                          e.photo_selected,e.applied,e.automatic_photo_decision,r.report_type,r.reason AS report_reason,
                          h.change_reason,h.previous_staff_selected_statuses,h.previous_staff_selected_selections,
                          h.next_staff_selected_statuses,h.next_staff_selected_selections,p.decision_reason
                   FROM attendance_event_log e
                   LEFT JOIN attendance_report_submissions r ON r.id=e.report_submission_id
                   LEFT JOIN attendance_record_histories h ON h.id=e.attendance_history_id
                   LEFT JOIN team_attendance_photos p ON p.id=e.photo_id
                   WHERE e.generation_id=? AND e.session_id=? AND e.membership_id=?
                     AND (?::timestamptz IS NULL OR (e.occurred_at,e.id) < (?::timestamptz,?::bigint))
                   ORDER BY e.occurred_at DESC,e.id DESC LIMIT ?""",
                { rs, _ -> event(rs) }, generationId, sessionId, membershipId,
                cursor?.occurredAt?.let(Timestamp::from), cursor?.occurredAt?.let(Timestamp::from), cursor?.eventId, limit,
            )
            AttendanceDetailSnapshot(summary, rows)
        }
    } catch (e: DataAccessException) { throw AttendancePersistenceException(e) }
      catch (e: TransactionException) { throw AttendancePersistenceException(e) }

    private fun summary(rs: ResultSet): AttendanceDetailSummary {
        val reportType = rs.getString("report_type")?.let(::normalizeReportType)
        val selection = rs.explicitStaffOverride()
        val rawStatus = rs.getString("presence_status")?.let(AttendancePresenceStatus::valueOf)
        return AttendanceDetailSummary(
            membershipId = rs.getLong("membership_id"),
            name = rs.getString("name"),
            position = rs.getString("position")?.let(Position::valueOf),
            latestReport = reportType?.let {
                val types = (rs.getArray("report_types").array as Array<*>).map { type -> normalizeReportType(type as String) }
                AttendanceDetailLatestReport(it, rs.getString("reason"), rs.getTimestamp("submitted_at").toInstant(), types)
            },
            rawAttendanceStatus = rawStatus,
            selectedStatuses = selection?.statuses.orEmpty(),
            effectiveStatus = selection?.let {
                AttendanceScore.displayStatus(AttendanceScoreInput(
                    rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("ends_at").toInstant(),
                    requireNotNull(rawStatus), null, null, closed = rs.getTimestamp("attendance_closed_at") != null,
                    explicitStaffOverride = it,
                ))
            },
            correctedAt = selection?.changedAt,
            badgeDistributed = rs.getTimestamp("badge_verified_at") != null,
            badgeDistributedAt = rs.getTimestamp("badge_verified_at")?.toInstant(),
        )
    }

    private fun event(rs: ResultSet): AttendanceDetailEvent {
        val type = AttendanceDetailEventType.valueOf(rs.getString("event_type"))
        val photoId = rs.getLong("photo_id").takeUnless { rs.wasNull() }
        val actorId = rs.getLong("actor_staff_id").takeUnless { rs.wasNull() }
        return AttendanceDetailEvent(
            eventId = rs.getLong("id"), type = type, occurredAt = rs.getTimestamp("occurred_at").toInstant(),
            legacy = rs.getBoolean("legacy"),
            reportType = rs.getString("report_type")?.let(::normalizeReportType),
            reason = rs.getString("report_reason") ?: rs.getString("change_reason") ?: rs.getString("decision_reason"),
            checkedInAt = rs.getTimestamp("checked_in_at")?.toInstant(),
            earlyLeaveAt = rs.getTimestamp("early_leave_at")?.toInstant(),
            previousStatus = rs.getString("previous_status")?.let(AttendancePresenceStatus::valueOf),
            nextStatus = rs.getString("next_status")?.let(AttendancePresenceStatus::valueOf),
            badgeDistributed = rs.getBoolean("badge_distributed").takeUnless { rs.wasNull() },
            photoId = photoId, photoDecision = rs.getString("photo_decision"),
            photoSelected = rs.getBoolean("photo_selected").takeUnless { rs.wasNull() },
            applied = rs.getBoolean("applied").takeUnless { rs.wasNull() }, actorStaffId = actorId,
            previousSelectedStatuses = rs.getString("previous_staff_selected_selections")?.let(::decodeStaffSelectionsJson)
                ?: decodeStaffSelection(rs.getString("previous_staff_selected_statuses")),
            nextSelectedStatuses = rs.getString("next_staff_selected_selections")?.let(::decodeStaffSelectionsJson)
                ?: decodeStaffSelection(rs.getString("next_staff_selected_statuses")),
            automaticPhotoDecision = rs.getBoolean("automatic_photo_decision"),
        )
    }

    private fun normalizeReportType(raw: String): String = if (raw == "ONE_HOUR_LATE" || raw == "THREE_HOUR_LATE") "LATE" else raw
}
