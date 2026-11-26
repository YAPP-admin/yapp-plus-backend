package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.port.AttendanceEventWritePort
import backend.yappplus.session.SessionId
import backend.yappplus.user.MembershipId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresAttendanceEventAdapter(private val jdbc: JdbcTemplate) : AttendanceEventWritePort {
    override fun codeCheckIn(sessionId: SessionId, membershipId: MembershipId, checkedInAt: Instant,
                             status: AttendancePresenceStatus, appUser: Boolean) = writeOne {
        jdbc.update(
            """INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,
                   attendance_record_id,checked_in_at,next_status)
               SELECT ar.generation_id,ar.session_id,ar.membership_id,?,ar.checked_in_at,
                      ar.id,ar.checked_in_at,ar.presence_status
               FROM attendance_records ar
               WHERE ar.session_id=? AND ar.membership_id=? AND ar.verification_method='CODE'
                 AND ar.checked_in_at IS NOT NULL AND ar.presence_status=?""",
            if (appUser) "APP_CHECK_IN" else "CODE_CHECK_IN", sessionId.value, membershipId.value, status.name,
        )
    }

    fun reportSubmitted(submissionId: Long) = writeOne {
        jdbc.update(
            """INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,report_submission_id)
               SELECT generation_id,session_id,membership_id,'REPORT_SUBMITTED',submitted_at,id
               FROM attendance_report_submissions WHERE id=?""", submissionId,
        )
    }

    fun staffCorrection(historyId: Long) = writeOne {
        jdbc.update(
            """INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,
                   attendance_record_id,attendance_history_id,actor_staff_id,previous_status,next_status,
                   checked_in_at,early_leave_at)
               SELECT ar.generation_id,ar.session_id,ar.membership_id,'STAFF_CORRECTION',h.changed_at,
                      ar.id,h.id,h.changed_by_staff_id,h.presence_status,ar.presence_status,
                      ar.checked_in_at,ar.early_leave_at
               FROM attendance_record_histories h
               JOIN attendance_records ar ON ar.id=h.attendance_record_id AND ar.generation_id=h.generation_id
               WHERE h.id=?""", historyId,
        )
    }

    fun badgeChanged(sessionId: Long, membershipId: Long, enabled: Boolean, actorStaffId: Long, at: Instant) = writeOne {
        jdbc.update(
            """INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,
                   attendance_record_id,actor_staff_id,badge_distributed)
               SELECT generation_id,session_id,membership_id,?, ?,id,?,?
               FROM attendance_records WHERE session_id=? AND membership_id=?""",
            if (enabled) "BADGE_DISTRIBUTED" else "BADGE_CANCELLED", Timestamp.from(at), actorStaffId, enabled,
            sessionId, membershipId,
        )
    }

    fun photoDecision(photoId: Long, appliedMemberships: Set<Long>? = null) {
        val affected = appliedMemberships?.toList().orEmpty()
        val predicate = when {
            appliedMemberships == null -> "p.status = 'APPROVED' AND ar.id IS NOT NULL AND ar.staff_override_status IS NULL"
            affected.isEmpty() -> "FALSE"
            else -> "pm.membership_id IN (${affected.joinToString(",") { "?" }})"
        }
        try {
            jdbc.update(
                """INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,
                       photo_id,actor_staff_id,photo_decision,photo_selected,applied,next_status,automatic_photo_decision)
                   SELECT p.generation_id,p.session_id,pm.membership_id,'TEAM_PHOTO_DECISION',p.decision_at,
                          p.id,p.decision_by_staff_id,p.status,pm.selected,result.applied,
                          CASE WHEN result.applied THEN CASE WHEN pm.selected THEN 'PRESENT' ELSE 'ABSENT' END ELSE NULL END,
                          p.automatically_approved
                   FROM team_attendance_photos p
                   JOIN team_attendance_photo_members pm ON pm.photo_id=p.id
                   LEFT JOIN attendance_records ar ON ar.session_id=p.session_id AND ar.membership_id=pm.membership_id
                   CROSS JOIN LATERAL (SELECT ($predicate) AS applied) result
                   WHERE p.id=? AND p.status IN ('APPROVED','REJECTED')""", *affected.toTypedArray(), photoId,
            )
        } catch (e: DataAccessException) { throw AttendancePersistenceException(e) }
    }

    private inline fun writeOne(block: () -> Int) {
        val count = try { block() } catch (e: DataAccessException) { throw AttendancePersistenceException(e) }
        if (count != 1) throw AttendancePersistenceException(IllegalStateException("Attendance event source changed."))
    }
}
