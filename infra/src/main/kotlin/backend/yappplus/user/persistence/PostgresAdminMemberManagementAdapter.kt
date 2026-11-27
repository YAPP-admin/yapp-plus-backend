package backend.yappplus.user.persistence

import backend.yappplus.attendance.persistence.PostgresAttendanceScoreQueryAdapter
import backend.yappplus.member.application.MembershipApprovalSelection
import backend.yappplus.member.application.AdminMemberAnchor
import backend.yappplus.member.application.AdminMemberChange
import backend.yappplus.member.application.AdminMemberConflictException
import backend.yappplus.member.application.AdminMemberDetail
import backend.yappplus.member.application.AdminMemberFilter
import backend.yappplus.member.application.AdminMemberGenerationNotFoundException
import backend.yappplus.member.application.AdminMemberIneligibleException
import backend.yappplus.member.application.AdminMemberItem
import backend.yappplus.member.application.AdminMemberManagementPort
import backend.yappplus.member.application.AdminMemberNotFoundException
import backend.yappplus.member.application.AdminMemberPage
import backend.yappplus.member.application.AdminMemberPersistenceException
import backend.yappplus.member.application.AdminMemberTeamOption
import backend.yappplus.member.application.AdminPreviousActivity
import backend.yappplus.member.application.CorrectAdminMemberCommand
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Membership
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import backend.yappplus.user.Position
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant

@Repository
internal class PostgresAdminMemberManagementAdapter(
    private val jdbc: JdbcTemplate,
    private val scores: PostgresAttendanceScoreQueryAdapter,
) : AdminMemberManagementPort {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun list(generationId: Long, filter: AdminMemberFilter, anchor: AdminMemberAnchor?, limit: Int): AdminMemberPage {
      try {
        requireGeneration(generationId)
        val sql = StringBuilder(
            """SELECT m.id member_id, ms.id membership_id, u.name, u.phone_number, u.created_at,
                      ms.position, ms.status, ms.admin_revision, t.name team_name
               FROM memberships ms JOIN members m ON m.id = ms.member_id
               JOIN users u ON u.id = ms.user_id
               LEFT JOIN teams t ON t.id = ms.team_id AND t.deleted_at IS NULL
               WHERE ms.generation_id = ? AND m.review_status = 'APPROVED'
                 AND u.deleted_at IS NULL AND ms.status <> 'WITHDRAWN'""".trimIndent(),
        )
        val args = mutableListOf<Any>(generationId)
        filter.name?.let { sql.append(" AND u.name = ?"); args.add(it) }
        filter.position?.let { sql.append(" AND ms.position = ? AND ms.status = 'PLAYER'"); args.add(it.name) }
        filter.teamId?.let {
            sql.append(" AND ms.team_id = ? AND ms.status = 'PLAYER' AND t.id IS NOT NULL")
            args.add(it)
        }
        if (anchor != null) {
            sql.append(" AND (u.created_at, m.id) < (?, ?)")
            args.add(Timestamp.from(anchor.signedUpAt))
            args.add(anchor.memberId)
        }
        sql.append(" ORDER BY u.created_at DESC, m.id DESC LIMIT ?")
        args.add(limit + 1)
        val rows = jdbc.query(sql.toString(), { rs, _ ->
            MemberRow(rs.getLong("member_id"), rs.getLong("membership_id"), rs.getString("name"),
                rs.getString("phone_number"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("position")?.let(Position::valueOf), MembershipStatus.valueOf(rs.getString("status")),
                rs.getLong("admin_revision"), rs.getString("team_name"))
        }, *args.toTypedArray())
        val page = rows.take(limit)
        val generationNumber = generationNumber(generationId)
        val previous = loadPrevious(page.map { it.memberId }, generationNumber)
        val pageScores = scores.adminScores(page.map { it.membershipId }, generationId)
        val items = page.map { it.toItem(previous[it.memberId].orEmpty(), pageScores.getValue(it.membershipId)) }
        val next = if (rows.size > limit) page.last().let { AdminMemberAnchor(it.signedUpAt, it.memberId) } else null
        return AdminMemberPage(items, next)
      } catch (e: DataAccessException) { throw AdminMemberPersistenceException(e) }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun detail(generationId: Long, memberId: Long): AdminMemberDetail {
      try {
        requireGeneration(generationId)
        val row = jdbc.query(
            """SELECT m.id member_id, ms.id membership_id, u.name, u.phone_number, u.created_at,
                      ms.position, ms.status, ms.admin_revision, t.name team_name
               FROM memberships ms JOIN members m ON m.id = ms.member_id
               JOIN users u ON u.id = ms.user_id
               LEFT JOIN teams t ON t.id = ms.team_id AND t.deleted_at IS NULL
               WHERE ms.generation_id = ? AND m.id = ? AND m.review_status = 'APPROVED'
                 AND u.deleted_at IS NULL AND ms.status <> 'WITHDRAWN'""".trimIndent(),
            { rs, _ -> MemberRow(rs.getLong("member_id"), rs.getLong("membership_id"), rs.getString("name"),
                rs.getString("phone_number"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("position")?.let(Position::valueOf), MembershipStatus.valueOf(rs.getString("status")),
                rs.getLong("admin_revision"), rs.getString("team_name")) }, generationId, memberId,
        ).singleOrNull() ?: throw AdminMemberNotFoundException()
        val changes = jdbc.query(
            """SELECT field_name, before_value, after_value, changed_by_staff_id, changed_at FROM (
                 SELECT field_name, before_value, after_value, changed_by_staff_id, changed_at, id, 0 AS kind
                 FROM membership_admin_changes WHERE membership_id = ?
                 UNION ALL
                 SELECT 'NAME', before_name, after_name, changed_by_staff_id, changed_at, id, 1 AS kind
                 FROM user_admin_name_changes WHERE user_id = (SELECT user_id FROM members WHERE id = ?)
               ) changes ORDER BY changed_at DESC, kind DESC, id DESC""".trimIndent(),
            { rs, _ -> AdminMemberChange(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getTimestamp(5).toInstant()) }, row.membershipId, memberId,
        )
        val previous = loadPrevious(listOf(row.memberId), generationNumber(generationId))
        return AdminMemberDetail(row.toItem(previous[row.memberId].orEmpty(), scores.adminScore(row.membershipId, generationId)),
            row.phoneNumber, row.revision, changes, generationId)
      } catch (e: DataAccessException) { throw AdminMemberPersistenceException(e) }
    }

    @Transactional(readOnly = true)
    override fun teamOptions(generationId: Long): List<AdminMemberTeamOption> {
      try {
        requireGeneration(generationId)
        return jdbc.query(
            """SELECT t.id, t.name, count(u.id) player_count FROM teams t
               LEFT JOIN memberships ms ON ms.team_id = t.id AND ms.status = 'PLAYER'
               LEFT JOIN users u ON u.id = ms.user_id AND u.deleted_at IS NULL
               WHERE t.generation_id = ? AND t.deleted_at IS NULL GROUP BY t.id, t.name ORDER BY t.id""".trimIndent(),
            { rs, _ -> AdminMemberTeamOption(rs.getLong(1), rs.getString(2), rs.getInt(3)) }, generationId,
        )
      } catch (e: DataAccessException) { throw AdminMemberPersistenceException(e) }
    }

    @Transactional
    override fun correct(command: CorrectAdminMemberCommand): AdminMemberDetail {
      try {
        requireGeneration(command.generationId)
        // Withdrawal locks User before Membership. Keep the same order to avoid deadlocks.
        val userId = jdbc.query(
            """SELECT u.id FROM memberships ms JOIN members m ON m.id = ms.member_id
               JOIN users u ON u.id = ms.user_id WHERE ms.generation_id = ? AND m.id = ?""".trimIndent(),
            { rs, _ -> rs.getLong(1) }, command.generationId, command.memberId,
        ).singleOrNull() ?: throw AdminMemberNotFoundException()
        val user = jdbc.query(
            "SELECT deleted_at IS NULL, name FROM users WHERE id = ? FOR UPDATE",
            { rs, _ -> rs.getBoolean(1) to rs.getString(2) }, userId,
        ).singleOrNull() ?: throw AdminMemberNotFoundException()
        if (!user.first) throw AdminMemberIneligibleException()
        val nameChanged = command.name != null && command.name != user.second
        if (nameChanged) {
            // Global name edits invalidate every generation's stale editor, with deterministic lock order.
            jdbc.queryForList("SELECT id FROM memberships WHERE user_id = ? ORDER BY id FOR UPDATE", Long::class.java, userId)
        }
        val row = jdbc.query(
            """SELECT ms.id, ms.position, ms.status, ms.status_changed_at, ms.admin_revision,
                      ms.joined_as, ms.joined_at
               FROM memberships ms JOIN members m ON m.id = ms.member_id
               WHERE ms.generation_id = ? AND m.id = ? AND m.review_status = 'APPROVED' FOR UPDATE OF ms""".trimIndent(),
            { rs, _ -> CorrectRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
                rs.getLong(5), rs.getString(6), rs.getTimestamp(7).toInstant()) },
            command.generationId, command.memberId,
        ).singleOrNull() ?: throw AdminMemberNotFoundException()
        if (row.status == "WITHDRAWN") throw AdminMemberIneligibleException()
        if (row.revision != command.expectedRevision) throw AdminMemberConflictException()
        val targetGenerationId = command.targetGenerationId ?: command.generationId
        if (targetGenerationId != command.generationId) {
            requireGeneration(targetGenerationId)
            if (jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM memberships WHERE user_id = ? AND generation_id = ?)",
                    Boolean::class.java, userId, targetGenerationId) == true) {
                throw AdminMemberConflictException("Membership already exists for the target generation.")
            }
        }
        val newPosition = command.position?.name
        val newStatus = command.status.name
        val now = maxOf(Instant.now(), row.statusChangedAt.plusMillis(1))
        val at = Timestamp.from(now)
        if (nameChanged) {
            jdbc.update("UPDATE users SET name = ?, updated_at = ? WHERE id = ?", command.name, at, userId)
            jdbc.update("""INSERT INTO user_admin_name_changes(user_id, before_name, after_name, changed_by_staff_id, changed_at)
                VALUES (?, ?, ?, ?, ?)""".trimIndent(), userId, user.second, command.name, command.actorStaffId, at)
            val sourceExclusion = if (targetGenerationId == command.generationId) " AND id <> ?" else ""
            val args = mutableListOf<Any>(at, userId)
            if (sourceExclusion.isNotEmpty()) args.add(row.membershipId)
            jdbc.update("UPDATE memberships SET admin_revision = admin_revision + 1, updated_at = ? WHERE user_id = ?$sourceExclusion", *args.toTypedArray())
        }
        if (targetGenerationId != command.generationId) {
            addGeneration(command, userId, targetGenerationId, now)
            return detail(targetGenerationId, command.memberId)
        }
        if (row.position == newPosition && row.status == newStatus && !nameChanged) return detail(command.generationId, command.memberId)
        val membership = Membership(MembershipId(row.membershipId), UserId(userId), GenerationId(command.generationId),
            MembershipEntryRole.valueOf(row.joinedAs), MembershipStatus.valueOf(row.status),
            row.position?.let(Position::valueOf), row.joinedAt, row.statusChangedAt)
        membership.correct(command.position, command.status, now)
        jdbc.update(
            """UPDATE memberships SET position = ?, status = ?, status_changed_at = ?,
               admin_revision = admin_revision + 1, updated_at = ? WHERE id = ?""".trimIndent(),
            newPosition, newStatus, if (row.status == newStatus) Timestamp.from(row.statusChangedAt) else at, at, row.membershipId,
        )
        if (row.status != newStatus) {
            jdbc.update("INSERT INTO membership_status_histories(membership_id, previous_status, changed_status, changed_at) VALUES (?, ?, ?, ?)",
                row.membershipId, row.status, newStatus, at)
        }
        if (row.position != newPosition) audit(row.membershipId, "POSITION", row.position, newPosition, command.actorStaffId, at)
        if (row.status != newStatus) audit(row.membershipId, "STATUS", row.status, newStatus, command.actorStaffId, at)
        return detail(command.generationId, command.memberId)
      } catch (e: DataAccessException) { throw AdminMemberPersistenceException(e) }
    }

    private fun addGeneration(command: CorrectAdminMemberCommand, userId: Long, generationId: Long, now: Instant) {
        val selection = MembershipApprovalSelection.entries.single { it.finalStatus == command.status }
        val initialStatus = MembershipStatus.valueOf(selection.joinedAs.name)
        val changedAt = if (initialStatus == command.status) now else now.plusMillis(1)
        val id = requireNotNull(jdbc.queryForObject(
            """INSERT INTO memberships(user_id, member_id, generation_id, joined_as, status, position, joined_at, status_changed_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""".trimIndent(), Long::class.java,
            userId, command.memberId, generationId, selection.joinedAs.name, command.status.name,
            command.position?.name, Timestamp.from(now), Timestamp.from(changedAt),
        ))
        if (initialStatus != command.status) {
            jdbc.update("INSERT INTO membership_status_histories(membership_id, previous_status, changed_status, changed_at) VALUES (?, ?, ?, ?)",
                id, initialStatus.name, command.status.name, Timestamp.from(changedAt))
        }
        jdbc.update("""INSERT INTO member_review_histories(member_id, event_type, reviewed_by_staff_id, review_source,
            role, position, generation_id, selected_membership_status, created_at)
            VALUES (?, 'APPROVED_MANUALLY', ?, 'STAFF', ?, ?, ?, ?, ?)""".trimIndent(),
            command.memberId, command.actorStaffId, selection.memberRole.name, command.position?.name,
            generationId, command.status.name, Timestamp.from(changedAt))
        audit(id, "GENERATION_ADDED", null, generationId.toString(), command.actorStaffId, Timestamp.from(now))
    }

    private fun audit(membershipId: Long, field: String, before: String?, after: String?, staffId: Long, at: Timestamp) {
        jdbc.update("""INSERT INTO membership_admin_changes(membership_id, field_name, before_value, after_value, changed_by_staff_id, changed_at)
            VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(), membershipId, field, before, after, staffId, at)
    }

    private fun MemberRow.toItem(previous: List<AdminPreviousActivity>, score: Int?): AdminMemberItem =
        AdminMemberItem(memberId, membershipId, name, position, status, previous, score, signedUpAt, teamName)

    private fun generationNumber(generationId: Long): Int =
        requireNotNull(jdbc.queryForObject("SELECT number FROM generations WHERE id = ?", Int::class.java, generationId))

    private fun loadPrevious(memberIds: List<Long>, generationNumber: Int): Map<Long, List<AdminPreviousActivity>> {
        if (memberIds.isEmpty()) return emptyMap()
        val placeholders = memberIds.joinToString(",") { "?" }
        return jdbc.query(
            """SELECT ms.member_id, g.number, ms.status, ms.position FROM memberships ms
               JOIN generations g ON g.id = ms.generation_id WHERE ms.member_id IN ($placeholders)
               AND g.number < ? ORDER BY ms.member_id, g.number DESC""".trimIndent(),
            { rs, _ -> rs.getLong(1) to AdminPreviousActivity(rs.getInt(2),
                MembershipStatus.valueOf(rs.getString(3)), rs.getString(4)?.let(Position::valueOf)) },
            *memberIds.toTypedArray(), generationNumber,
        ).groupBy({ it.first }, { it.second })
    }

    private fun requireGeneration(generationId: Long) {
        if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM generations WHERE id = ?)", Boolean::class.java, generationId) != true) {
            throw AdminMemberGenerationNotFoundException()
        }
    }

    private data class MemberRow(val memberId: Long, val membershipId: Long, val name: String,
        val phoneNumber: String?, val signedUpAt: Instant, val position: Position?, val status: MembershipStatus,
        val revision: Long, val teamName: String?)
    private data class CorrectRow(val membershipId: Long, val position: String?, val status: String,
        val statusChangedAt: Instant, val revision: Long, val joinedAs: String, val joinedAt: Instant)
}
