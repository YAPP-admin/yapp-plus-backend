package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.AttendanceVerificationMethod
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.StaffAttendanceOverride
import backend.yappplus.attendance.application.ClosedAttendanceCorrectionException
import backend.yappplus.attendance.AttendanceReportTimes
import backend.yappplus.attendance.AttendanceScore
import backend.yappplus.attendance.AttendanceScoreInput
import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.application.AdminAttendanceList
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AdminAttendanceRow
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceSessionNotFoundException
import backend.yappplus.attendance.application.TeamPhotoPendingException
import backend.yappplus.session.SessionId
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresAdminAttendanceAdapter(
    private val jdbc: JdbcTemplate,
    private val events: PostgresAttendanceEventAdapter,
    transactionManager: PlatformTransactionManager,
) : AdminAttendancePort {
    private val readTransaction = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    override fun list(generationId: GenerationId, sessionId: Long, cursor: Long?, size: Int): AdminAttendanceList = try {
        require(size > 0) { "Page size must be positive." }
        requireNotNull(readTransaction.execute {
            val session = requireSession(generationId, sessionId)
            val rows = jdbc.query(
                """
                SELECT m.id AS membership_id, u.name, m.position, r.report_type, r.reason, r.submitted_at, r.report_types, ar.checked_in_at,
                       ar.presence_status, ar.staff_override_status, ar.staff_override_policy_version, ar.score_delta, ar.badge_verified_at, ar.early_leave_at, ar.staff_selected_statuses, ar.staff_override_at
                FROM memberships m
                JOIN users u ON u.id = m.user_id
                LEFT JOIN attendance_records ar ON ar.membership_id = m.id AND ar.session_id = ?
                LEFT JOIN LATERAL (
                    SELECT x.report_type, x.reason, x.submitted_at,
                           CASE WHEN x.bundle_revision_id IS NULL THEN ARRAY[x.report_type] ELSE ARRAY(
                               SELECT y.report_type FROM attendance_report_submissions y
                               WHERE y.bundle_revision_id = x.bundle_revision_id ORDER BY y.id
                           ) END AS report_types FROM active_attendance_report_submissions x
                    WHERE x.session_id = ? AND x.membership_id = m.id
                    ORDER BY x.submitted_at DESC, x.id DESC LIMIT 1
                ) r ON TRUE
                WHERE m.generation_id = ? AND m.status = 'PLAYER' AND (?::bigint IS NULL OR m.id > ?)
                ORDER BY m.id
                LIMIT ?
                """.trimIndent(),
                { rs, _ ->
                    val memberId = rs.getLong("membership_id")
                    val checkedInAt = rs.getTimestamp("checked_in_at")?.toInstant()
                    val status = AttendancePresenceStatus.valueOf(rs.getString("presence_status") ?: "UNDECIDED")
                    val storedScore = rs.getInt("score_delta").takeUnless { rs.wasNull() }
                    val earlyLeaveAt = rs.getTimestamp("early_leave_at")?.toInstant()
                    val override = rs.getString("staff_override_status")?.let(AttendancePresenceStatus::valueOf)
                    val reportType = rs.getString("report_type")?.let { if (it == "ONE_HOUR_LATE" || it == "THREE_HOUR_LATE") "LATE" else it }
                    AttendanceListRow(
                        item = AdminAttendanceRow(
                            memberId, rs.getString("name"), rs.getString("position"), reportType,
                            rs.getString("reason"), checkedInAt, earlyLeaveAt, status, storedScore,
                            rs.getTimestamp("badge_verified_at") != null, rs.getTimestamp("badge_verified_at")?.toInstant(),
                            latestReportTypes = (rs.getArray("report_types")?.array as? Array<*>).orEmpty().map { type ->
                                when (val raw = type as String) { "ONE_HOUR_LATE", "THREE_HOUR_LATE" -> "LATE"; else -> raw }
                            },
                            latestReportSubmittedAt = rs.getTimestamp("submitted_at")?.toInstant(),
                        ),
                        staffOverrideStatus = override,
                        policyVersion = attendanceScorePolicyVersion((rs.getObject("staff_override_policy_version") as? Number)?.toInt()),
                        explicitOverride = rs.explicitStaffOverride(),
                    )
                },
                sessionId, sessionId, generationId.value, cursor, cursor, size.toLong() + 1,
            )
            val page = rows.take(size)
            val calculationIds = page.filter { session.closedAt == null || it.item.scoreDelta == null }
                .map { it.item.membershipId }
            val reports = findReportTimes(sessionId, calculationIds)
            val items = page.map { row ->
                val item = row.item
                val input = AttendanceScoreInput(
                    startsAt = session.startsAt,
                    endsAt = session.endsAt,
                    status = item.status,
                    checkedInAt = item.checkedInAt,
                    earlyLeaveAt = item.earlyLeaveAt,
                    reports = reports[item.membershipId] ?: AttendanceReportTimes(),
                    closed = session.closedAt != null,
                    staffOverrideStatus = row.staffOverrideStatus,
                    staffOverridePolicyVersion = row.policyVersion,
                    explicitStaffOverride = row.explicitOverride,
                )
                item.copy(
                    scoreDelta = if (session.closedAt != null) item.scoreDelta else AttendanceScore.delta(input),
                    selectedStatuses = row.explicitOverride?.statuses.orEmpty(),
                    effectiveStatus = AttendanceScore.displayStatus(input),
                    correctedAt = row.explicitOverride?.changedAt,
                )
            }
            AdminAttendanceList(items, items.lastOrNull()?.membershipId?.takeIf { rows.size > size })
        })
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    } catch (exception: TransactionException) {
        throw AttendancePersistenceException(exception)
    }

    private fun findReportTimes(sessionId: Long, membershipIds: List<Long>): Map<Long, AttendanceReportTimes> {
        if (membershipIds.isEmpty()) return emptyMap()
        val placeholders = membershipIds.joinToString(",") { "?" }
        val reports = jdbc.query(
            """SELECT DISTINCT ON (membership_id, CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END)
                      membership_id,
                      CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END AS report_type,
                      submitted_at
               FROM active_attendance_report_submissions
               WHERE session_id = ? AND membership_id IN ($placeholders)
               ORDER BY membership_id,
                        CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END,
                        submitted_at DESC, id DESC""".trimIndent(),
            { rs, _ -> Triple(rs.getLong("membership_id"), rs.getString("report_type"), rs.getTimestamp("submitted_at").toInstant()) },
            sessionId, *membershipIds.toTypedArray(),
        )
        return reports.groupBy { it.first }.mapValues { (_, memberReports) ->
            val times = memberReports.associate { it.second to it.third }
            AttendanceReportTimes(times["LATE"], times["EARLY_LEAVE"], times["ABSENT"])
        }
    }

    private data class AttendanceListRow(
        val item: AdminAttendanceRow,
        val staffOverrideStatus: AttendancePresenceStatus?,
        val policyVersion: AttendanceScorePolicyVersion,
        val explicitOverride: StaffAttendanceOverride?,
    )

    @Transactional
    override fun overrideStatus(
        generationId: GenerationId,
        sessionId: Long,
        membershipId: MembershipId,
        statuses: Set<StaffAttendanceSelection>,
        reason: String?,
        actor: StaffId,
    ) {
        try {
            val session = requireSession(generationId, sessionId, forUpdate = true)
            if (session.closedAt != null) throw ClosedAttendanceCorrectionException()
            require(reason == null || reason.length <= 500) { "Override reason must be 500 characters or fewer." }
            ensureRecords(session)
            val previous = requireNotNull(jdbc.query(
                """SELECT id, presence_status, staff_override_status, staff_auto_presence_status,
                          checked_in_at, early_leave_at, verification_method
                   FROM attendance_records WHERE session_id = ? AND membership_id = ? FOR UPDATE""",
                { rs, _ ->
                    val current = AutomaticAttendance(
                        AttendancePresenceStatus.valueOf(rs.getString("presence_status")),
                        rs.getTimestamp("checked_in_at"), rs.getTimestamp("early_leave_at"), rs.getString("verification_method"),
                    )
                    val baseline = rs.getString("staff_auto_presence_status")
                        ?.let { current.copy(status = AttendancePresenceStatus.valueOf(it)) }
                    PriorAttendance(rs.getLong("id"), current, rs.getString("staff_override_status") != null, baseline)
                }, sessionId, membershipId.value,
            ).singleOrNull()) { "Membership is not in this attendance roster." }
            if (statuses.isEmpty() && !previous.hasOverride) return
            val changedAt = requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java))
            val override = statuses.takeIf { it.isNotEmpty() }?.let { StaffAttendanceOverride(it, changedAt.toInstant()) }
            val baseline = previous.baseline ?: if (previous.hasOverride) legacyAutomaticAttendance(previous, session) else previous.current
            val automatic = if (override == null) approvedTeamAttendance(sessionId, membershipId.value, baseline) ?: baseline else baseline
            val status = override?.presence ?: automatic.status
            val historyId = jdbc.queryForObject("""INSERT INTO attendance_record_histories(
                    attendance_record_id, generation_id, presence_status, checked_in_at, verification_method,
                    early_leave_at, score_delta, staff_override_status, staff_override_policy_version,
                    previous_staff_selected_statuses, next_staff_selected_statuses, change_reason, changed_by_staff_id, changed_at)
                SELECT id, generation_id, presence_status, checked_in_at, verification_method,
                    early_leave_at, score_delta, staff_override_status, staff_override_policy_version, staff_selected_statuses, ?, ?, ?, ?
                FROM attendance_records WHERE id = ? RETURNING id""", Long::class.java,
                override?.toStoredSelection(), reason?.takeIf(String::isNotBlank) ?: "운영진 출결 정정",
                actor.value, changedAt, previous.recordId)!!
            val updated = jdbc.update("""
                UPDATE attendance_records SET presence_status = ?, staff_override_status = ?, staff_override_reason = ?,
                    staff_override_by_staff_id = ?, staff_override_at = ?, staff_override_policy_version = ?, staff_selected_statuses = ?,
                    staff_auto_presence_status = ?, checked_in_at = ?, verification_method = ?, early_leave_at = ?
                WHERE id = ?
            """.trimIndent(), status.name, override?.presence?.name, reason.takeIf { override != null },
                actor.value.takeIf { override != null }, changedAt.takeIf { override != null },
                if (override == null) AttendanceScorePolicyVersion.LEGACY.value else AttendanceScorePolicyVersion.STAFF_EXPLICIT_SELECTION.value,
                override?.toStoredSelection(), baseline.status.name.takeIf { override != null },
                automatic.checkedInAt, automatic.verificationMethod, automatic.earlyLeaveAt, previous.recordId)
            check(updated == 1) { "Locked attendance record was not updated." }
            events.staffCorrection(historyId)
        } catch (exception: DataAccessException) {
            throw AttendancePersistenceException(exception)
        }
    }

    private fun legacyAutomaticAttendance(previous: PriorAttendance, session: SessionRow): AutomaticAttendance {
        val recorded = jdbc.query(
            """SELECT presence_status, checked_in_at, early_leave_at, verification_method FROM attendance_record_histories
               WHERE attendance_record_id = ? AND staff_override_status IS NULL AND staff_override_policy_version = 1
                 AND checked_in_at IS NOT NULL AND verification_method IN ('CODE', 'TEAM')
               ORDER BY changed_at, id LIMIT 1""",
            { rs, _ ->
                AutomaticAttendance(AttendancePresenceStatus.valueOf(rs.getString("presence_status")),
                    rs.getTimestamp("checked_in_at"), rs.getTimestamp("early_leave_at"), rs.getString("verification_method"))
            }, previous.recordId,
        ).singleOrNull()
        val verified = previous.current
        val checkedInAt = verified.checkedInAt?.toInstant()
        if (checkedInAt != null && verified.verificationMethod in setOf(AttendanceVerificationMethod.CODE.name, AttendanceVerificationMethod.TEAM.name)) {
            val status = when {
                checkedInAt < session.startsAt.plusSeconds(60) -> AttendancePresenceStatus.PRESENT
                checkedInAt <= session.startsAt.plusSeconds(3600) -> AttendancePresenceStatus.LATE_ONE_HOUR
                checkedInAt <= session.startsAt.plusSeconds(10800) -> AttendancePresenceStatus.LATE_THREE_HOUR
                else -> AttendancePresenceStatus.ABSENT
            }
            return verified.copy(status = status, earlyLeaveAt = recorded?.earlyLeaveAt)
        }
        if (recorded != null) return recorded
        return AutomaticAttendance(AttendancePresenceStatus.UNDECIDED, null, null, null)
    }

    private fun approvedTeamAttendance(sessionId: Long, membershipId: Long, baseline: AutomaticAttendance): AutomaticAttendance? =
        jdbc.query(
            """SELECT p.submitted_at, pm.selected FROM team_attendance_photos p
               JOIN team_attendance_photo_members pm ON pm.photo_id = p.id
               WHERE p.session_id = ? AND pm.membership_id = ? AND p.status = 'APPROVED'
               ORDER BY p.decision_at DESC NULLS LAST, p.id DESC LIMIT 1""",
            { rs, _ ->
                if (rs.getBoolean("selected")) baseline.copy(
                    status = AttendancePresenceStatus.PRESENT, checkedInAt = rs.getTimestamp("submitted_at"),
                    verificationMethod = AttendanceVerificationMethod.TEAM.name,
                ) else baseline.copy(status = AttendancePresenceStatus.ABSENT, checkedInAt = null, verificationMethod = null)
            }, sessionId, membershipId,
        ).singleOrNull()

    private data class AutomaticAttendance(
        val status: AttendancePresenceStatus,
        val checkedInAt: Timestamp?,
        val earlyLeaveAt: Timestamp?,
        val verificationMethod: String?,
    )

    private data class PriorAttendance(
        val recordId: Long,
        val current: AutomaticAttendance,
        val hasOverride: Boolean,
        val baseline: AutomaticAttendance?,
    )

    @Transactional
    override fun toggleBadge(generationId: GenerationId, sessionId: Long, membershipId: MembershipId, enabled: Boolean, actor: StaffId) {
        requireSession(generationId, sessionId, forUpdate = true)
        val badgeRows = jdbc.query("SELECT badge_verified_at FROM attendance_records WHERE session_id=? AND membership_id=? FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1)?.toInstant() }, sessionId, membershipId.value)
        if (badgeRows.isEmpty()) return
        val issuedAt = badgeRows.single()
        if ((issuedAt != null) == enabled) return
        val now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)!!.toInstant()
        jdbc.update("UPDATE attendance_records SET badge_verified_by_staff_id = ?, badge_verified_at = ? WHERE session_id = ? AND membership_id = ?",
            if (enabled) actor.value else null, if (enabled) Timestamp.from(now) else null, sessionId, membershipId.value)
        events.badgeChanged(sessionId, membershipId.value, enabled, actor.value, now)
    }

    @Transactional
    override fun close(generationId: GenerationId, sessionId: Long, actor: StaffId) {
        val session = requireSession(generationId, sessionId, forUpdate = true)
        if (session.closedAt != null) return
        if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM team_attendance_photos WHERE session_id = ? AND status = 'PENDING')", Boolean::class.java, sessionId) == true) {
            throw TeamPhotoPendingException()
        }
        ensureRecords(session)
        val closedAt = requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java))
        jdbc.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?", closedAt, sessionId)
        jdbc.update("UPDATE attendance_records SET presence_status = 'ABSENT', close_generated_at = ? WHERE session_id = ? AND presence_status = 'UNDECIDED'", closedAt, sessionId)
        val membershipIds = jdbc.query("SELECT membership_id FROM attendance_records WHERE session_id = ? ORDER BY membership_id FOR UPDATE", { rs, _ -> rs.getLong(1) }, sessionId)
        membershipIds.forEach { recalculateOne(session, it, closedAt) }
    }

    @Transactional
    override fun cancelClose(generationId: GenerationId, sessionId: Long, actor: StaffId) {
        requireSession(generationId, sessionId, forUpdate = true)
        val reopened = jdbc.update("UPDATE sessions SET attendance_closed_at = NULL WHERE id = ? AND attendance_closed_at IS NOT NULL AND clock_timestamp() < (SELECT ends_at FROM sessions WHERE id = ?)", sessionId, sessionId)
        if (reopened == 1) {
            jdbc.update("UPDATE attendance_records SET presence_status = 'UNDECIDED', close_generated_at = NULL, score_delta = NULL, score_calculated_at = NULL WHERE session_id = ? AND close_generated_at IS NOT NULL", sessionId)
        }
    }

    private fun recalculateOne(session: SessionRow, membershipId: Long, closedAt: Timestamp) {
        val record = jdbc.query("SELECT presence_status, checked_in_at, early_leave_at, staff_override_status, staff_override_policy_version, staff_selected_statuses, staff_override_at FROM attendance_records WHERE session_id = ? AND membership_id = ?", { rs, _ ->
            ScoreRecord(AttendancePresenceStatus.valueOf(rs.getString(1)), rs.getTimestamp(2)?.toInstant(), rs.getTimestamp(3)?.toInstant(), rs.getString(4)?.let(AttendancePresenceStatus::valueOf), attendanceScorePolicyVersion(rs.getInt(5)), rs.explicitStaffOverride())
        }, session.id, membershipId).singleOrNull() ?: return
        val delta = score(session, membershipId, record.status, record.checkedInAt, record.earlyLeaveAt, true, record.override, record.policyVersion, record.explicitOverride)
        check(delta != null) { "Actual attendance time is required to calculate the final score." }
        jdbc.update("UPDATE attendance_records SET score_delta = ?, score_calculated_at = ? WHERE session_id = ? AND membership_id = ?", delta, closedAt, session.id, membershipId)
    }

    private fun ensureRecords(session: SessionRow) {
        jdbc.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status)
            SELECT ?, ?, m.id, 'UNDECIDED' FROM memberships m
            WHERE m.generation_id = ? AND m.status = 'PLAYER'
            ON CONFLICT (session_id, membership_id) DO NOTHING""",
            session.generationId, session.id, session.generationId)
    }

    private fun score(session: SessionRow, membershipId: Long, status: AttendancePresenceStatus, checkedInAt: Instant?, earlyLeaveAt: Instant?, closed: Boolean, override: AttendancePresenceStatus?, policyVersion: AttendanceScorePolicyVersion, explicitOverride: StaffAttendanceOverride?): Int? {
        val reports = jdbc.query(
            """SELECT DISTINCT ON (CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END)
                      report_type, submitted_at FROM active_attendance_report_submissions
               WHERE session_id = ? AND membership_id = ?
               ORDER BY CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END,
                        submitted_at DESC, id DESC""",
            { rs, _ -> rs.getString(1) to rs.getTimestamp(2).toInstant() }, session.id, membershipId,
        ).associate { (type, time) -> (if (type.endsWith("LATE")) "LATE" else type) to time }
        return AttendanceScore.delta(AttendanceScoreInput(
            startsAt = session.startsAt,
            endsAt = session.endsAt,
            status = status,
            checkedInAt = checkedInAt,
            earlyLeaveAt = earlyLeaveAt,
            reports = AttendanceReportTimes(reports["LATE"], reports["EARLY_LEAVE"], reports["ABSENT"]),
            closed = closed,
            staffOverrideStatus = override,
            staffOverridePolicyVersion = policyVersion,
            explicitStaffOverride = explicitOverride,
        ))
    }

    private fun requireSession(generationId: GenerationId, sessionId: Long, forUpdate: Boolean = false): SessionRow =
        jdbc.query(
            "SELECT id, generation_id, starts_at, ends_at, attendance_closed_at FROM sessions WHERE id = ? AND generation_id = ? AND deleted_at IS NULL ${if (forUpdate) "FOR UPDATE" else ""}",
            { rs, _ -> SessionRow(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getTimestamp(5)?.toInstant()) },
            sessionId, generationId.value,
        ).singleOrNull() ?: throw AttendanceSessionNotFoundException(SessionId(sessionId))

    private data class SessionRow(val id: Long, val generationId: Long, val startsAt: Instant, val endsAt: Instant, val closedAt: Instant?)
    private data class ScoreRecord(val status: AttendancePresenceStatus, val checkedInAt: Instant?, val earlyLeaveAt: Instant?, val override: AttendancePresenceStatus?, val policyVersion: AttendanceScorePolicyVersion,
        val explicitOverride: StaffAttendanceOverride?)
}
