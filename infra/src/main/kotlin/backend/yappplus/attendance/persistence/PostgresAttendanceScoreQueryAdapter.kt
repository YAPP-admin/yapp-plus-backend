package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceReportTimes
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.attendance.application.AttendanceScoreQueryPort
import backend.yappplus.attendance.application.AttendanceScoreSession
import backend.yappplus.attendance.application.AttendanceScoreSnapshot
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AdminConfirmedAttendanceCalculator
import backend.yappplus.attendance.application.AdminConfirmedAttendanceSession
import backend.yappplus.attendance.application.AdminConfirmedAttendanceSnapshot
import backend.yappplus.user.UserId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@Repository
internal class PostgresAttendanceScoreQueryAdapter(private val jdbc: JdbcTemplate) : AttendanceScoreQueryPort {
    /** Selected-generation Staff view retains confirmed scores after a PLAYER changes status. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun adminScore(membershipId: Long, generationId: Long): Int? = adminScores(listOf(membershipId), generationId).getValue(membershipId)

    /** A page requires three reads regardless of the number of members: memberships, histories, closed sessions. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun adminScores(membershipIds: List<Long>, generationId: Long): Map<Long, Int?> =
        adminConfirmedSnapshots(membershipIds, generationId).mapValues { (_, snapshot) ->
            AdminConfirmedAttendanceCalculator.calculate(snapshot).totalScore
        }

    /** Joins the caller's read transaction so Staff member and score projections share one DB snapshot. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun adminConfirmedSnapshots(membershipIds: List<Long>, generationId: Long): Map<Long, AdminConfirmedAttendanceSnapshot> = try {
        val ids = membershipIds.distinct()
        if (ids.isEmpty()) emptyMap() else loadAdminConfirmedSnapshots(ids, generationId)
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    private fun loadAdminConfirmedSnapshots(ids: List<Long>, generationId: Long): Map<Long, AdminConfirmedAttendanceSnapshot> {
        val placeholders = ids.joinToString(",") { "?" }
        val memberships = jdbc.query(
            "SELECT id, joined_as, status, joined_at, status_changed_at FROM memberships WHERE generation_id = ? AND id IN ($placeholders)",
            { rs, _ -> MembershipRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getTimestamp(5).toInstant()) },
            generationId, *ids.toTypedArray(),
        ).associateBy { it.id }
        if (memberships.size != ids.size) throw AttendanceScoreInconsistentException()
        val histories = jdbc.query(
            "SELECT membership_id, previous_status, changed_status, changed_at FROM membership_status_histories WHERE membership_id IN ($placeholders) ORDER BY membership_id, changed_at, id",
            { rs, _ -> rs.getLong(1) to StatusChange(rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()) },
            *ids.toTypedArray(),
        ).groupBy({ it.first }, { it.second })
        val sessions = ids.associateWith { mutableListOf<AdminConfirmedAttendanceSession>() }
        jdbc.query(
            """
            SELECT m.id membership_id, s.id session_id, s.name session_name, s.starts_at, s.ends_at, s.attendance_closed_at, ar.presence_status,
                   ar.checked_in_at, ar.early_leave_at, ar.staff_override_status, ar.staff_override_policy_version, ar.score_delta, ar.staff_selected_statuses, ar.staff_override_at, ar.normal_present_from_team_photo,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = m.id AND x.report_type IN ('LATE', 'ONE_HOUR_LATE', 'THREE_HOUR_LATE')) AS late_report_at,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = m.id AND x.report_type = 'EARLY_LEAVE') AS early_report_at,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = m.id AND x.report_type = 'ABSENT') AS absent_report_at
            FROM memberships m JOIN sessions s ON s.generation_id = m.generation_id
            LEFT JOIN attendance_records ar ON ar.session_id = s.id AND ar.membership_id = m.id
            WHERE m.id IN ($placeholders) AND s.generation_id = ? AND s.deleted_at IS NULL AND s.attendance_closed_at IS NOT NULL
              AND (m.joined_at <= s.attendance_closed_at OR ar.retroactively_registered)
            ORDER BY m.id, s.id
            """.trimIndent(),
            { rs, _ ->
                val id = rs.getLong("membership_id")
                val membership = memberships.getValue(id)
                val history = histories[id].orEmpty()
                val closedAt = rs.getTimestamp("attendance_closed_at").toInstant()
                val status = rs.getString("presence_status")
                if (status == null) {
                    if (!membership.joinedAt.isAfter(closedAt) && statusAt(membership, history, closedAt) == "PLAYER") {
                        throw AttendanceScoreInconsistentException()
                    }
                } else {
                    sessions.getValue(id).add(AdminConfirmedAttendanceSession(
                        rs.getLong("session_id"), rs.getString("session_name"), rs.getTimestamp("starts_at").toInstant(),
                        AttendanceScoreInput(
                            startsAt = rs.getTimestamp("starts_at").toInstant(),
                            endsAt = rs.getTimestamp("ends_at").toInstant(),
                            status = status.toPresence(),
                            checkedInAt = rs.getTimestamp("checked_in_at")?.toInstant(),
                            earlyLeaveAt = rs.getTimestamp("early_leave_at")?.toInstant(),
                            reports = AttendanceReportTimes(
                                rs.getTimestamp("late_report_at")?.toInstant(),
                                rs.getTimestamp("early_report_at")?.toInstant(),
                                rs.getTimestamp("absent_report_at")?.toInstant(),
                            ),
                            closed = true,
                            staffOverrideStatus = rs.getString("staff_override_status")?.toPresence(),
                            staffOverridePolicyVersion = attendanceScorePolicyVersion((rs.getObject("staff_override_policy_version") as? Number)?.toInt()),
                            explicitStaffOverride = rs.explicitStaffOverride(),
                            normalPresentFromTeamPhoto = rs.getBoolean("normal_present_from_team_photo"),
                        ),
                        rs.getInt("score_delta").takeUnless { rs.wasNull() },
                    ))
                }
            }, *ids.toTypedArray(), generationId,
        )
        return memberships.mapValues { (id, membership) ->
            val history = histories[id].orEmpty()
            statusAt(membership, history, Instant.MAX)
            val rows = sessions.getValue(id)
            val everPlayer = membership.joinedAs == "PLAYER" || history.any { it.changed == "PLAYER" }
            AdminConfirmedAttendanceSnapshot(everPlayer, rows)
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun load(userId: UserId, date: LocalDate): AttendanceScoreSnapshot = try {
        loadInSnapshot(userId, date)
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    private fun loadInSnapshot(userId: UserId, date: LocalDate): AttendanceScoreSnapshot {
        val generations = jdbc.query(
            "SELECT id FROM generations WHERE activity_started_at <= ? AND activity_ended_at >= ? ORDER BY id",
            { rs, _ -> rs.getLong(1) }, date, date,
        )
        if (generations.size != 1) return AttendanceScoreSnapshot(generations, false, emptyList())
        val generationId = generations.single()
        val membership = jdbc.query(
            "SELECT id, joined_as, status, joined_at, status_changed_at FROM memberships WHERE generation_id = ? AND user_id = ?",
            { rs, _ -> MembershipRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getTimestamp(5).toInstant()) },
            generationId, userId.value,
        ).singleOrNull()
        if (membership?.status != "PLAYER") return AttendanceScoreSnapshot(generations, false, emptyList())

        val history = loadHistory(membership.id)
        return AttendanceScoreSnapshot(generations, true, loadSessions(membership, generationId, history))
    }

    private fun loadHistory(membershipId: Long): List<StatusChange> = jdbc.query(
            "SELECT previous_status, changed_status, changed_at FROM membership_status_histories WHERE membership_id = ? ORDER BY changed_at, id",
            { rs, _ -> StatusChange(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant()) }, membershipId,
        )

    private fun loadSessions(membership: MembershipRow, generationId: Long, history: List<StatusChange>): List<AttendanceScoreSession> =
        jdbc.query(
            """
            SELECT s.starts_at, s.ends_at, s.attendance_closed_at, ar.presence_status,
                   ar.checked_in_at, ar.early_leave_at, ar.staff_override_status, ar.staff_override_policy_version, ar.score_delta, ar.staff_selected_statuses, ar.staff_override_at, ar.normal_present_from_team_photo,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = ? AND x.report_type IN ('LATE', 'ONE_HOUR_LATE', 'THREE_HOUR_LATE')) AS late_report_at,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = ? AND x.report_type = 'EARLY_LEAVE') AS early_report_at,
                   (SELECT max(x.submitted_at) FROM active_attendance_report_submissions x WHERE x.session_id = s.id AND x.membership_id = ? AND x.report_type = 'ABSENT') AS absent_report_at
            FROM sessions s
            LEFT JOIN attendance_records ar ON ar.session_id = s.id AND ar.membership_id = ?
            WHERE s.generation_id = ? AND s.deleted_at IS NULL AND s.attendance_closed_at IS NOT NULL
              AND (s.attendance_closed_at >= ? OR ar.retroactively_registered)
            ORDER BY s.id
            """.trimIndent(),
            { rs, _ ->
                val closedAt = rs.getTimestamp("attendance_closed_at").toInstant()
                val status = rs.getString("presence_status")
                if (status == null) {
                    if (!membership.joinedAt.isAfter(closedAt) && statusAt(membership, history, closedAt) == "PLAYER") {
                        throw AttendanceScoreInconsistentException()
                    }
                    null
                } else {
                    AttendanceScoreSession(
                        AttendanceScoreInput(
                            startsAt = rs.getTimestamp("starts_at").toInstant(),
                            endsAt = rs.getTimestamp("ends_at").toInstant(),
                            status = status.toPresence(),
                            checkedInAt = rs.getTimestamp("checked_in_at")?.toInstant(),
                            earlyLeaveAt = rs.getTimestamp("early_leave_at")?.toInstant(),
                            reports = AttendanceReportTimes(
                                rs.getTimestamp("late_report_at")?.toInstant(),
                                rs.getTimestamp("early_report_at")?.toInstant(),
                                rs.getTimestamp("absent_report_at")?.toInstant(),
                            ),
                            closed = true,
                            staffOverrideStatus = rs.getString("staff_override_status")?.toPresence(),
                            staffOverridePolicyVersion = attendanceScorePolicyVersion((rs.getObject("staff_override_policy_version") as? Number)?.toInt()),
                            explicitStaffOverride = rs.explicitStaffOverride(),
                            normalPresentFromTeamPhoto = rs.getBoolean("normal_present_from_team_photo"),
                        ),
                        rs.getInt("score_delta").takeUnless { rs.wasNull() },
                    )
                }
            }, membership.id, membership.id, membership.id, membership.id, generationId, Timestamp.from(membership.joinedAt),
        ).filterNotNull().also { statusAt(membership, history, Instant.MAX) }

    private fun statusAt(membership: MembershipRow, history: List<StatusChange>, at: Instant): String {
        var status = membership.joinedAs
        var changedAt = membership.joinedAt
        var statusAtClose = status
        for (change in history) {
            if (!change.changedAt.isAfter(changedAt) || change.previous != status) throw AttendanceScoreInconsistentException()
            if (change.changedAt == at) throw AttendanceScoreInconsistentException()
            if (change.changedAt.isBefore(at)) statusAtClose = change.changed
            status = change.changed
            changedAt = change.changedAt
        }
        if (status != membership.status || changedAt != membership.statusChangedAt) throw AttendanceScoreInconsistentException()
        return statusAtClose
    }

    private fun String.toPresence(): AttendancePresenceStatus =
        runCatching { AttendancePresenceStatus.valueOf(this) }.getOrElse { throw AttendanceScoreInconsistentException() }

    private data class MembershipRow(val id: Long, val joinedAs: String, val status: String, val joinedAt: Instant, val statusChangedAt: Instant)
    private data class StatusChange(val previous: String, val changed: String, val changedAt: Instant)
}
