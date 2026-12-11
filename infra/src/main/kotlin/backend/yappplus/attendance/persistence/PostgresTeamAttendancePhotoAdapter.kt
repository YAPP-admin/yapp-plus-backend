package backend.yappplus.attendance.persistence

import backend.yappplus.notification.persistence.NotificationMutationGate
import java.security.MessageDigest
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

import backend.yappplus.attendance.AttendanceVerificationWindow
import backend.yappplus.session.SessionType
import backend.yappplus.attendance.application.*
import backend.yappplus.user.GenerationId
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresTeamAttendancePhotoAdapter(private val jdbc: JdbcTemplate, private val events: PostgresAttendanceEventAdapter) : TeamPhotoPort {
    override fun reserve(command: TeamPhotoPresignCommand, imageKey: String, expiresAt: Instant) {
        requireActiveUser(command.userId.value)
        val session = session(command.sessionId, lock = true)
        val member = member(session.generationId, command.userId.value)
        requireOpenTeam(session)
        requireTeamCanSubmit(session, member.teamId, member.id)
        jdbc.update(
            """INSERT INTO team_attendance_photo_uploads(generation_id, session_id, team_id, uploader_membership_id,
                image_key, content_type, size_bytes, checksum_sha256, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            session.generationId, session.id, member.teamId, member.id, imageKey,
            command.contentType, command.sizeBytes, command.checksumSha256, Timestamp.from(expiresAt),
        )
    }

    override fun uploadFor(command: TeamPhotoSubmitCommand): TeamPhotoUploadReservation {
        val upload = jdbc.query(
            """SELECT u.session_id, m.user_id, u.image_key, u.content_type, u.size_bytes, u.checksum_sha256
                FROM team_attendance_photo_uploads u JOIN memberships m ON m.id = u.uploader_membership_id
                JOIN users account ON account.id = m.user_id AND account.deleted_at IS NULL
                WHERE u.image_key = ? AND u.session_id = ? AND m.user_id = ? AND u.submitted_at IS NULL
                  AND u.expires_at > clock_timestamp()""",
            { rs, _ -> TeamPhotoUploadReservation(rs.getLong(1), command.userId, rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6)) },
            command.imageKey, command.sessionId, command.userId.value,
        ).singleOrNull() ?: throw TeamPhotoUnavailableException("Upload reservation is unavailable.")
        return upload
    }

    override fun submit(command: TeamPhotoSubmitCommand, inspected: TeamPhotoInspect): TeamPhotoSubmitted {
        requireActiveUser(command.userId.value)
        val session = session(command.sessionId, lock = true)
        requireOpenTeam(session)
        val member = member(session.generationId, command.userId.value)
        requireTeamCanSubmit(session, member.teamId, member.id)
        val reservation = jdbc.query(
            """SELECT id, team_id FROM team_attendance_photo_uploads
                WHERE image_key = ? AND session_id = ? AND uploader_membership_id = ?
                  AND submitted_at IS NULL AND expires_at > clock_timestamp() FOR UPDATE""",
            { rs, _ -> rs.getLong(1) to rs.getLong(2) }, command.imageKey, command.sessionId, member.id,
        ).singleOrNull() ?: throw TeamPhotoUnavailableException("Upload reservation is unavailable.")
        if (reservation.second != member.teamId) throw TeamPhotoUnavailableException("Team has changed.")
        val roster = jdbc.query(
            """SELECT m.id, u.name FROM memberships m JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
                WHERE m.generation_id = ? AND m.team_id = ? AND m.status = 'PLAYER' ORDER BY m.id FOR SHARE OF m""",
            { rs, _ -> rs.getLong(1) to rs.getString(2) }, session.generationId, member.teamId,
        )
        val rosterIds = roster.map { it.first }.toSet()
        if (member.id !in command.selectedMembershipIds || !rosterIds.containsAll(command.selectedMembershipIds)) {
            throw TeamPhotoInvalidException("Selection must include the uploader and only current team members.")
        }
        val current = jdbc.query(
            "SELECT id FROM team_attendance_photos WHERE session_id = ? AND team_id = ? AND status = 'PENDING' FOR UPDATE",
            { rs, _ -> rs.getLong(1) }, session.id, member.teamId,
        ).singleOrNull()
        if (current != null) jdbc.update("UPDATE team_attendance_photos SET status = 'REPLACED' WHERE id = ?", current)
        ensureRecords(session)
        val now = requireOpenTeam(session)
        val photoId = jdbc.queryForObject(
            """INSERT INTO team_attendance_photos(upload_id, generation_id, session_id, team_id, uploader_membership_id,
                image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""",
            Long::class.java, reservation.first, session.generationId, session.id, member.teamId, member.id,
            command.imageKey, inspected.objectVersionId, inspected.contentType, inspected.sizeBytes,
            inspected.checksumSha256, Timestamp.from(inspected.uploadedAt), Timestamp.from(now),
        )!!
        roster.forEach { (id, name) ->
            jdbc.update("INSERT INTO team_attendance_photo_members(photo_id, membership_id, user_name, selected) VALUES (?, ?, ?, ?)",
                photoId, id, name, id in command.selectedMembershipIds)
        }
        jdbc.update("UPDATE team_attendance_photo_uploads SET submitted_at = ? WHERE id = ?", Timestamp.from(now), reservation.first)
        return TeamPhotoSubmitted(photoId, now, "PENDING")
    }

    override fun list(generationId: GenerationId, sessionId: Long): List<TeamPhotoView> = try {
        val session = session(sessionId)
        if (session.generationId != generationId.value) throw TeamPhotoNotFoundException()
        // Each query is fully materialized before the next borrows a connection.
        val photos = jdbc.query(
            """SELECT p.id, p.team_id, t.name AS team_name, m.user_id, u.name AS uploader_name,
                p.submitted_at, p.uploaded_at, p.image_key, p.object_version_id, p.status
                FROM team_attendance_photos p JOIN teams t ON t.id = p.team_id
                JOIN memberships m ON m.id = p.uploader_membership_id JOIN users u ON u.id = m.user_id
                WHERE p.session_id = ? ORDER BY p.submitted_at DESC, p.id DESC""",
            { rs, _ -> PhotoRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getTimestamp(6).toInstant(), rs.getTimestamp(7).toInstant(), rs.getString(8), rs.getString(9), rs.getString(10)) },
            sessionId,
        )
        if (photos.isEmpty()) emptyList() else {
            val members = members(photos.map { it.id }, sessionId)
            val reports = reports(members.map { it.membershipId }.distinct(), sessionId)
            val membersByPhoto = members.groupBy { it.photoId }
            photos.map { photo ->
                val views = membersByPhoto[photo.id].orEmpty().map { member ->
                    val status = if (photo.status == "PENDING" && (member.currentStatus == null || member.currentStatus == "UNDECIDED")) {
                        if (member.selected) "PRESENT" else "ABSENT"
                    } else member.currentStatus ?: "UNDECIDED"
                    TeamPhotoMemberView(member.membershipId, member.name, member.selected, status,
                        listOf("LATE", "EARLY_LEAVE", "ABSENT").map { type ->
                            val key = member.membershipId to type
                            reports[key] ?: TeamPhotoReportView(type, false, null)
                        })
                }
                TeamPhotoView(photo.id, photo.teamId, photo.teamName, photo.uploaderId, photo.uploaderName,
                    photo.submittedAt, photo.uploadedAt, photo.imageKey, photo.versionId, photo.status, views)
            }
        }
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    }

    override fun decide(command: TeamPhotoDecisionCommand): TeamPhotoDecided {
        if (command.decision == TeamPhotoDecision.APPROVED) NotificationMutationGate.actor(jdbc)
        val session = session(command.sessionId, lock = true)
        if (session.generationId != command.generationId.value) throw TeamPhotoNotFoundException()
        if (session.closedAt != null) throw TeamPhotoUnavailableException("Attendance is closed.")
        val photo = jdbc.query(
            "SELECT team_id, submitted_at FROM team_attendance_photos WHERE id = ? AND session_id = ? AND status = 'PENDING' FOR UPDATE",
            { rs, _ -> rs.getLong(1) to rs.getTimestamp(2).toInstant() }, command.photoId, session.id,
        ).singleOrNull() ?: throw TeamPhotoNotFoundException()
        ensureRecords(session)
        val now = dbNow()
        val appliedMemberships = if (command.decision == TeamPhotoDecision.APPROVED) {
            jdbc.query(
                """UPDATE attendance_records ar SET
                    presence_status = CASE WHEN pm.selected THEN 'PRESENT' ELSE 'ABSENT' END,
                    checked_in_at = CASE WHEN pm.selected THEN ?::timestamptz ELSE NULL END,
                    verification_method = CASE WHEN pm.selected THEN 'TEAM' ELSE NULL END,
                    normal_present_from_team_photo = pm.selected,
                    updated_at = ?
                    FROM team_attendance_photo_members pm
                    WHERE pm.photo_id = ? AND pm.membership_id = ar.membership_id AND ar.session_id = ?
                      AND ar.staff_override_status IS NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM team_attendance_photos prior
                          JOIN team_attendance_photo_members previous ON previous.photo_id = prior.id
                          WHERE prior.session_id = ar.session_id AND prior.status = 'APPROVED'
                            AND previous.membership_id = ar.membership_id AND NOT previous.selected
                      )
                    RETURNING ar.membership_id""",
                { rs, _ -> rs.getLong(1) },
                Timestamp.from(photo.second), Timestamp.from(now), command.photoId, session.id,
            ).toSet()
        } else emptySet()
        jdbc.update(
            """UPDATE team_attendance_photos SET status = ?, decision_by_staff_id = ?, decision_at = ?, decision_reason = ? WHERE id = ?""",
            command.decision.name, command.actor.value, Timestamp.from(now), command.reason, command.photoId,
        )
        events.photoDecision(command.photoId, appliedMemberships)
        if (command.decision == TeamPhotoDecision.APPROVED) {
            enqueueApprovalNotification(session.id, command.photoId, now)
        }
        return TeamPhotoDecided(command.photoId, command.decision.name, now)
    }

    private fun enqueueApprovalNotification(sessionId: Long, photoId: Long, now: Instant) {
        val recipients = jdbc.query(
            """SELECT DISTINCT m.user_id
               FROM team_attendance_photo_members pm
               JOIN attendance_records ar ON ar.session_id = ? AND ar.membership_id = pm.membership_id
               JOIN memberships m ON m.id = pm.membership_id AND m.generation_id = ar.generation_id AND m.status = 'PLAYER'
               JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
               JOIN members account ON account.user_id = u.id AND account.review_status = 'APPROVED'
               WHERE pm.photo_id = ? AND pm.selected
                 AND ar.presence_status IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR',
                    'EARLY_LEAVE', 'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR')
               ORDER BY m.user_id""",
            { rs, _ -> rs.getLong(1) }, sessionId, photoId,
        )
        if (recipients.isEmpty()) return
        val startsAt = jdbc.queryForObject("SELECT starts_at FROM sessions WHERE id = ?", Timestamp::class.java, sessionId)!!
        val date = DateTimeFormatter.ofPattern("M월 d일(E)", Locale.KOREAN)
            .withZone(ZoneId.of("Asia/Seoul")).format(startsAt.toInstant())
        val body = "$date 팀 세션"
        val key = "team-photo-approval:$photoId"
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val createdAt = Timestamp.from(now)
        val jobId = jdbc.query(
            """INSERT INTO notification_jobs(source, session_id, idempotency_key, request_fingerprint, content,
                   target_role, status, created_at, push_title, push_body, navigation_target)
               VALUES ('TEAM_PHOTO_APPROVAL', ?, ?, ?, ?, 'PLAYER', 'QUEUED', ?, '팀 세션 출석이 확인됐어요', ?, 'HOME')
               ON CONFLICT (idempotency_key) WHERE source='TEAM_PHOTO_APPROVAL' DO NOTHING RETURNING id""",
            { rs, _ -> rs.getLong(1) }, sessionId, key, fingerprint, body, createdAt, body,
        ).singleOrNull() ?: return
        jdbc.batchUpdate(
            "INSERT INTO notification_recipients(job_id, user_id, created_at) VALUES (?,?,?)",
            recipients.map { arrayOf<Any>(jobId, it, createdAt) },
        )
        jdbc.update("INSERT INTO notification_status_history(job_id,status,changed_at) VALUES (?,'QUEUED',?)", jobId, createdAt)
    }

    override fun cleanupCandidates(now: Instant, limit: Int): List<TeamPhotoCleanupCandidate> = jdbc.query(
        """SELECT image_key, uploaded_at FROM (
            SELECT p.image_key, p.uploaded_at FROM team_attendance_photos p
            WHERE p.deleted_at IS NULL AND ((p.uploaded_at AT TIME ZONE 'UTC') + INTERVAL '6 months') AT TIME ZONE 'UTC' <= ?
            UNION ALL
            SELECT u.image_key, NULL::timestamptz AS uploaded_at FROM team_attendance_photo_uploads u
            WHERE u.deleted_at IS NULL AND u.submitted_at IS NULL AND u.expires_at <= ?
        ) expired ORDER BY uploaded_at NULLS FIRST LIMIT ?""",
        { rs, _ -> TeamPhotoCleanupCandidate(rs.getString(1), rs.getTimestamp(2)?.toInstant()) }, Timestamp.from(now), Timestamp.from(now), limit,
    )

    @Transactional
    override fun markDeleted(imageKey: String) {
        jdbc.update("UPDATE team_attendance_photos SET deleted_at = clock_timestamp() WHERE image_key = ? AND deleted_at IS NULL", imageKey)
        jdbc.update("UPDATE team_attendance_photo_uploads SET deleted_at = clock_timestamp() WHERE image_key = ? AND deleted_at IS NULL", imageKey)
    }

    override fun countOverdue(now: Instant): Long = jdbc.queryForObject(
        "SELECT COUNT(*) FROM team_attendance_photos WHERE deleted_at IS NULL AND (((uploaded_at AT TIME ZONE 'UTC') + INTERVAL '6 months' + INTERVAL '24 hours') AT TIME ZONE 'UTC') < ?",
        Long::class.java, Timestamp.from(now),
    ) ?: 0

    private fun members(photoIds: List<Long>, sessionId: Long): List<PhotoMemberRow> = jdbc.query(
        """SELECT pm.photo_id, pm.membership_id, pm.user_name, pm.selected, ar.presence_status
            FROM team_attendance_photo_members pm
            LEFT JOIN attendance_records ar ON ar.membership_id = pm.membership_id AND ar.session_id = ?
            WHERE pm.photo_id IN (${photoIds.joinToString(",") { "?" }}) ORDER BY pm.photo_id, pm.membership_id""",
        { rs, _ -> PhotoMemberRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getBoolean(4), rs.getString(5)) },
        sessionId, *photoIds.toTypedArray(),
    )

    private fun reports(membershipIds: List<Long>, sessionId: Long): Map<Pair<Long, String>, TeamPhotoReportView> {
        if (membershipIds.isEmpty()) return emptyMap()
        return jdbc.query(
            """SELECT DISTINCT ON (membership_id, normalized_type) membership_id, normalized_type, reason, submitted_at FROM (
                SELECT id, membership_id, submitted_at, reason,
                    CASE WHEN report_type IN ('ONE_HOUR_LATE','THREE_HOUR_LATE') THEN 'LATE' ELSE report_type END AS normalized_type
                FROM active_attendance_report_submissions WHERE session_id = ?
                    AND membership_id IN (${membershipIds.joinToString(",") { "?" }})
                ) reports ORDER BY membership_id, normalized_type, submitted_at DESC, id DESC""",
            { rs, _ ->
                val type = rs.getString(2)
                (rs.getLong(1) to type) to TeamPhotoReportView(type, true, rs.getString(3), rs.getTimestamp(4).toInstant())
            },
            sessionId, *membershipIds.toTypedArray(),
        ).toMap()
    }

    private data class PhotoRow(
        val id: Long, val teamId: Long, val teamName: String, val uploaderId: Long, val uploaderName: String?,
        val submittedAt: Instant, val uploadedAt: Instant, val imageKey: String, val versionId: String, val status: String,
    )
    private data class PhotoMemberRow(
        val photoId: Long, val membershipId: Long, val name: String?, val selected: Boolean, val currentStatus: String?,
    )

    private fun ensureRecords(session: Session) {
        jdbc.update(
            """INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status)
                SELECT ?, ?, m.id, 'UNDECIDED' FROM memberships m
                WHERE m.generation_id = ? AND m.status = 'PLAYER'
                ON CONFLICT (session_id, membership_id) DO NOTHING""",
            session.generationId, session.id, session.generationId,
        )
    }

    private fun requireTeamCanSubmit(session: Session, teamId: Long, membershipId: Long) {
        val lockedByApproval = jdbc.queryForObject(
            """SELECT EXISTS (
                   SELECT 1 FROM team_attendance_photos p
                   WHERE p.session_id = ? AND p.status = 'APPROVED'
                     AND (p.team_id = ? OR EXISTS (
                         SELECT 1 FROM team_attendance_photo_members pm
                         WHERE pm.photo_id = p.id AND pm.membership_id = ? AND NOT pm.selected
                     ))
               )""",
            Boolean::class.java, session.id, teamId, membershipId,
        ) == true
        if (lockedByApproval) throw TeamPhotoUnavailableException("Approved photo cannot be replaced.")
    }

    private fun requireOpenTeam(session: Session): Instant {
        val now = dbNow()
        if (session.type != "TEAM" || session.closedAt != null ||
            !AttendanceVerificationWindow.isOpen(SessionType.TEAM, session.startsAt, session.endsAt, now)) {
            throw TeamPhotoUnavailableException("TEAM attendance photo submission is unavailable.")
        }
        return now
    }

    private fun session(id: Long, lock: Boolean = false): Session = jdbc.query(
        "SELECT generation_id, session_type, starts_at, ends_at, attendance_closed_at FROM sessions WHERE id = ? AND deleted_at IS NULL ${if (lock) "FOR UPDATE" else ""}",
        { rs, _ -> Session(id, rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getTimestamp(5)?.toInstant()) }, id,
    ).singleOrNull() ?: throw TeamPhotoNotFoundException()

    private fun member(generationId: Long, userId: Long): Member = jdbc.query(
        "SELECT id, team_id FROM memberships WHERE generation_id = ? AND user_id = ? AND status = 'PLAYER' AND team_id IS NOT NULL FOR SHARE",
        { rs, _ -> Member(rs.getLong(1), rs.getLong(2)) }, generationId, userId,
    ).singleOrNull() ?: throw TeamPhotoNotEligibleException()

    private fun requireActiveUser(userId: Long) {
        val active = jdbc.query(
            "SELECT deleted_at FROM users WHERE id = ? FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1) == null }, userId,
        ).singleOrNull() == true
        if (!active) throw TeamPhotoNotEligibleException()
    }

    private fun dbNow(): Instant = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)!!.toInstant()
    private data class Session(val id: Long, val generationId: Long, val type: String, val startsAt: Instant, val endsAt: Instant, val closedAt: Instant?)
    private data class Member(val id: Long, val teamId: Long)
}
