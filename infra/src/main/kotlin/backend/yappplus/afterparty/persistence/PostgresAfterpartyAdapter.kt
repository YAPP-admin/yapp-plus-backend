package backend.yappplus.afterparty.persistence

import backend.yappplus.afterparty.*
import backend.yappplus.afterparty.application.*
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
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Repository
class PostgresAfterpartyAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) : AfterpartyPort {
    private val reads = TransactionTemplate(transactionManager).apply {
        isReadOnly = true; isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }
    private val writes = TransactionTemplate(transactionManager)

    override fun preview(generationId: Long, roles: Set<AfterpartyInvitationRole>): Int = read {
        requireGeneration(generationId)
        jdbc.queryForObject("""SELECT count(*) FROM memberships ms JOIN users u ON u.id=ms.user_id
            JOIN members m ON m.id=ms.member_id WHERE ms.generation_id=? AND $LIVE_MEMBERSHIP
            AND ms.status IN (${marks(roles.size)})""", Int::class.java, generationId, *roles.map { it.name }.toTypedArray())!!
    }

    override fun create(command: CreateAfterpartyCommand): AfterpartySummary = write {
        requireGeneration(command.generationId)
        val now = now()
        command.definition.requireFuture(now)
        val d = command.definition
        val id = jdbc.queryForObject("""INSERT INTO afterparties(generation_id,title,content,starts_at,deadline,created_by_staff_id,created_at,hyperlink)
            VALUES (?,?,?,?,?,?,?,?) RETURNING id""", Long::class.java, command.generationId, d.title, d.content,
            ts(d.startsAt), ts(d.deadline), command.staffId, ts(now), d.hyperlink)!!
        d.invitationRoles.forEach { jdbc.update("INSERT INTO afterparty_invitation_roles(afterparty_id,status) VALUES (?,?)", id, it.name) }
        // One statement snapshots the invitation qualification, role and team together.
        jdbc.update("""INSERT INTO afterparty_recipients(afterparty_id,generation_id,membership_id,user_id,
            role_at_creation,team_id_at_creation,team_name_at_creation)
            SELECT ?, ms.generation_id,ms.id,ms.user_id,ms.status,t.id,t.name
            FROM memberships ms JOIN users u ON u.id=ms.user_id JOIN members m ON m.id=ms.member_id
            LEFT JOIN teams t ON t.id=ms.team_id AND t.deleted_at IS NULL
            WHERE ms.generation_id=? AND $LIVE_MEMBERSHIP AND ms.status IN (${marks(d.invitationRoles.size)})""",
            id, command.generationId, *d.invitationRoles.map { it.name }.toTypedArray())
        summary(id, now)
    }

    override fun update(command: UpdateAfterpartyCommand): AfterpartySummary = write {
        jdbc.queryForList("SELECT id FROM afterparties WHERE id=? FOR UPDATE", command.afterpartyId)
            .singleOrNull() ?: throw AfterpartyNotFoundException()
        // Editing closes at the stored startsAt, judged after the row lock like voting.
        val now = now()
        val current = summary(command.afterpartyId, now)
        if (current.state == AfterpartyState.ENDED) throw AfterpartyEditClosedException()
        val hyperlinkChange = command.hyperlinkChange
        val updated = current.definition.copy(title = command.title, content = command.content,
            startsAt = command.startsAt, deadline = command.deadline,
            hyperlink = if (hyperlinkChange == null) current.definition.hyperlink else hyperlinkChange.value)
        // A later deadline reopens a closed survey; existing responses are kept.
        updated.requireFuture(now)
        jdbc.update("UPDATE afterparties SET title=?,content=?,starts_at=?,deadline=?,hyperlink=? WHERE id=?",
            updated.title, updated.content, ts(updated.startsAt), ts(updated.deadline), updated.hyperlink, command.afterpartyId)
        current.copy(definition = updated, state = updated.stateAt(now))
    }

    override fun adminList(generationId: Long, period: AfterpartyPeriod, anchor: AfterpartyListAnchor?, limit: Int) = read {
        requireGeneration(generationId)
        val now = now()
        val future = period == AfterpartyPeriod.UPCOMING
        val args = mutableListOf<Any>(generationId, ts(now))
        val cursor = anchor?.let {
            args.add(ts(it.startsAt)); args.add(it.id)
            " AND (a.starts_at,a.id) ${if (future) ">" else "<"} (?,?)"
        }.orEmpty()
        args.add(limit + 1)
        val rows = jdbc.query("$SUMMARY_SQL WHERE a.generation_id=? AND a.deadline ${if (future) ">" else "<="} ? $cursor ORDER BY a.starts_at ${if (future) "ASC" else "DESC"}, a.id ${if (future) "ASC" else "DESC"} LIMIT ?",
            { rs, _ -> summaryRow(rs, now) }, *args.toTypedArray())
        listPage(rows, limit) { it }
    }

    override fun adminDetail(afterpartyId: Long) = read { summary(afterpartyId, now()) }

    override fun groups(afterpartyId: Long): List<AfterpartyGroup> = read {
        summary(afterpartyId, now())
        jdbc.query("""SELECT CASE WHEN r.role_at_creation='STAFF' THEN 'STAFF'
            WHEN r.team_id_at_creation IS NULL THEN 'UNASSIGNED' ELSE 'TEAM' END kind,
            CASE WHEN r.role_at_creation='STAFF' THEN NULL ELSE r.team_id_at_creation END group_team_id,
            CASE WHEN r.role_at_creation='STAFF' THEN '운영진' WHEN r.team_id_at_creation IS NULL THEN '미배정'
            ELSE r.team_name_at_creation END group_name, count(*) total,
            count(*) FILTER(WHERE r.response='ATTENDING') attending,
            count(*) FILTER(WHERE r.response='NOT_ATTENDING') not_attending
            $RECIPIENT_FROM WHERE r.afterparty_id=? AND $LIVE_MEMBERSHIP
            GROUP BY 1,2,3 ORDER BY kind,group_team_id NULLS LAST""",
            { rs, _ -> AfterpartyGroup(AfterpartyGroupKind.valueOf(rs.getString("kind")), rs.nullLong("group_team_id"),
                rs.getString("group_name"), counts(rs)) }, afterpartyId)
    }

    override fun recipients(afterpartyId: Long, filter: AfterpartyResponseFilter, anchor: AfterpartyRecipientAnchor?, limit: Int) = read {
        val total = summary(afterpartyId, now()).counts.totalCount
        AfterpartyRecipientPage(total, recipientPage(afterpartyId, filter, anchor, limit))
    }

    override fun appList(userId: Long, filter: AfterpartyAppFilter, anchor: AfterpartyListAnchor?, limit: Int, scope: AfterpartyAppScope) = read {
        val now = now()
        val args = mutableListOf<Any>(userId)
        val scopeSql = when (scope) {
            AfterpartyAppScope.INVITED ->
                "own_response.response IS NOT NULL"
            AfterpartyAppScope.SETTLEMENT -> {
                args.add(userId)
                args.add(userId)
                "EXISTS (SELECT 1 $SETTLEMENT_WITH_ACTIVE_CREATOR AND s.afterparty_id=a.id AND $SETTLEMENT_VISIBLE_TO_USER)"
            }
        }
        val filterSql = when (filter) {
            AfterpartyAppFilter.ALL -> ""
            AfterpartyAppFilter.OPEN -> { args.add(ts(now)); " AND a.deadline>?" }
            AfterpartyAppFilter.CLOSED -> { args.add(ts(now)); " AND a.deadline<=?" }
        }
        val cursor = anchor?.let { args.add(ts(it.startsAt)); args.add(it.id); " AND (a.starts_at,a.id)<(?,?)" }.orEmpty()
        args.add(limit + 1)
        val rows = jdbc.query(
            """$SUMMARY_SELECT, own_response.response $SUMMARY_FROM
                LEFT JOIN LATERAL (
                    SELECT r.response $RECIPIENT_FROM
                    WHERE r.afterparty_id=a.id AND r.user_id=? AND $LIVE_MEMBERSHIP
                ) own_response ON TRUE
                WHERE $scopeSql $filterSql $cursor
                ORDER BY a.starts_at DESC,a.id DESC LIMIT ?""",
            { rs, _ -> AfterpartyAppListItem(summaryRow(rs, now), rs.getString("response")?.let(AfterpartyResponse::valueOf)) },
            *args.toTypedArray(),
        )
        listPage(rows, limit, AfterpartyAppListItem::summary)
    }

    override fun appDetail(afterpartyId: Long, userId: Long) = read {
        val recipient = own(afterpartyId, userId)
        AfterpartyAppDetail(summary(afterpartyId, now()), recipient.response)
    }

    override fun attendees(afterpartyId: Long, userId: Long, anchor: AfterpartyRecipientAnchor?, limit: Int) = read {
        if (own(afterpartyId, userId).response == AfterpartyResponse.UNANSWERED) throw AfterpartyResponseRequiredException()
        val total = summary(afterpartyId, now()).counts.attendingCount
        AfterpartyRecipientPage(total, recipientPage(afterpartyId, AfterpartyResponseFilter.ATTENDING, anchor, limit))
    }

    override fun respond(afterpartyId: Long, userId: Long, response: AfterpartyResponse): AfterpartySavedResponse = write {
        require(response != AfterpartyResponse.UNANSWERED)
        val recipientId = own(afterpartyId, userId).recipientId
        val locked = lockRecipient(afterpartyId, recipientId)
        // A request waiting on an administrator/withdrawal lock cannot use its old arrival time.
        val now = now()
        if (summary(afterpartyId, now).definition.deadline <= now) throw AfterpartyVotingClosedException()
        saveResponse(locked, response, now, null)
    }

    override fun adminRespond(afterpartyId: Long, recipientId: Long, staffId: Long, response: AfterpartyResponse) = write {
        val locked = lockRecipient(afterpartyId, recipientId)
        // Staff corrections intentionally ignore deadline and start time.
        saveResponse(locked, response, now(), staffId)
    }

    private fun saveResponse(before: AfterpartyRecipient, response: AfterpartyResponse, now: Instant, staffId: Long?): AfterpartySavedResponse {
        if (before.response == response) return AfterpartySavedResponse(before.recipientId, before.response, before.respondedAt)
        val respondedAt = now.takeUnless { response == AfterpartyResponse.UNANSWERED }
        jdbc.update("UPDATE afterparty_recipients SET response=?,responded_at=? WHERE id=?", response.name, respondedAt?.let(::ts), before.recipientId)
        if (staffId != null) jdbc.update("""INSERT INTO afterparty_response_histories(recipient_id,previous_response,response,
            previous_responded_at,responded_at,changed_by_staff_id,changed_at) VALUES (?,?,?,?,?,?,?)""",
            before.recipientId, before.response.name, response.name, before.respondedAt?.let(::ts), respondedAt?.let(::ts), staffId, ts(now))
        return AfterpartySavedResponse(before.recipientId, response, respondedAt)
    }

    private fun lockRecipient(afterpartyId: Long, recipientId: Long): AfterpartyRecipient {
        val identity = jdbc.query("SELECT user_id,membership_id FROM afterparty_recipients WHERE afterparty_id=? AND id=?",
            { rs, _ -> rs.getLong(1) to rs.getLong(2) }, afterpartyId, recipientId).singleOrNull() ?: throw AfterpartyNotFoundException()
        jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE", identity.first)
        jdbc.queryForList("SELECT id FROM memberships WHERE id=? FOR UPDATE", identity.second)
        jdbc.queryForList("SELECT id FROM afterparty_recipients WHERE id=? FOR UPDATE", recipientId)
        return own(afterpartyId, identity.first)
    }

    private fun own(afterpartyId: Long, userId: Long): AfterpartyRecipient = jdbc.query(
        "$RECIPIENT_SELECT $RECIPIENT_FROM WHERE r.afterparty_id=? AND r.user_id=? AND $LIVE_MEMBERSHIP",
        { rs, _ -> recipientRow(rs) }, afterpartyId, userId).singleOrNull() ?: throw AfterpartyNotFoundException()

    private fun recipientPage(afterpartyId: Long, filter: AfterpartyResponseFilter, anchor: AfterpartyRecipientAnchor?, limit: Int): AfterpartyPage<AfterpartyRecipient, AfterpartyRecipientAnchor> {
        val args = mutableListOf<Any>(afterpartyId)
        val responseSql = if (filter == AfterpartyResponseFilter.ALL) "" else { args.add(filter.name); " AND r.response=?" }
        val cursor = anchor?.let {
            if (it.respondedAt == null) { args.add(it.id); " AND r.responded_at IS NULL AND r.id>?" }
            else { args.add(ts(requireNotNull(it.respondedAt))); args.add(it.id); " AND (r.responded_at IS NULL OR (r.responded_at,r.id)>(?,?))" }
        }.orEmpty()
        args.add(limit + 1)
        val rows = jdbc.query("$RECIPIENT_SELECT $RECIPIENT_FROM WHERE r.afterparty_id=? AND $LIVE_MEMBERSHIP $responseSql $cursor ORDER BY r.responded_at ASC NULLS LAST,r.id ASC LIMIT ?",
            { rs, _ -> recipientRow(rs) }, *args.toTypedArray())
        val page = rows.take(limit)
        return AfterpartyPage(page, page.lastOrNull()?.takeIf { rows.size > limit }?.let { AfterpartyRecipientAnchor(it.respondedAt, it.recipientId) })
    }

    private fun summary(id: Long, now: Instant): AfterpartySummary = jdbc.query("$SUMMARY_SQL WHERE a.id=?",
        { rs, _ -> summaryRow(rs, now) }, id).singleOrNull() ?: throw AfterpartyNotFoundException()

    private fun summaryRow(rs: ResultSet, now: Instant): AfterpartySummary {
        val definition = AfterpartyDefinition(rs.getString("title"), rs.getString("content"),
            rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("deadline").toInstant(),
            rs.getString("roles").split(',').map(AfterpartyInvitationRole::valueOf).toSet(), rs.getString("hyperlink"))
        return AfterpartySummary(rs.getLong("id"), rs.getLong("generation_id"), rs.getInt("number"), definition, definition.stateAt(now), counts(rs))
    }
    private fun counts(rs: ResultSet) = AfterpartyCounts(rs.getInt("total"), rs.getInt("attending"), rs.getInt("not_attending"))
    private fun recipientRow(rs: ResultSet) = AfterpartyRecipient(rs.getLong("id"), rs.getLong("user_id"), rs.getLong("membership_id"),
        rs.getString("name"), rs.nullLong("team_id_at_creation"), rs.getString("team_name_at_creation"), rs.getString("position")?.let(Position::valueOf),
        AfterpartyResponse.valueOf(rs.getString("response")), rs.getTimestamp("responded_at")?.toInstant())
    private fun <T> listPage(rows: List<T>, limit: Int, summary: (T) -> AfterpartySummary): AfterpartyPage<T, AfterpartyListAnchor> {
        val page = rows.take(limit)
        val last = page.lastOrNull()?.takeIf { rows.size > limit }?.let(summary)
        return AfterpartyPage(page, last?.let { AfterpartyListAnchor(it.definition.startsAt, it.afterpartyId) })
    }
    private fun requireGeneration(id: Long) {
        if (jdbc.queryForObject("SELECT count(*) FROM generations WHERE id=?", Int::class.java, id) == 0) throw AfterpartyGenerationNotFoundException()
    }
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
    private fun <T : Any> read(block: () -> T): T = transaction(reads, block)
    private fun <T : Any> write(block: () -> T): T = transaction(writes, block)
    private fun <T : Any> transaction(template: TransactionTemplate, block: () -> T): T = try {
        requireNotNull(template.execute { block() })
    } catch (e: DataAccessException) { throw AfterpartyUnavailableException(e) }
      catch (e: TransactionException) { throw AfterpartyUnavailableException(e) }

    private companion object {
        const val LIVE_MEMBERSHIP = "u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND m.review_status='APPROVED'"
        const val RECIPIENT_FROM = "FROM afterparty_recipients r JOIN memberships ms ON ms.id=r.membership_id JOIN users u ON u.id=r.user_id JOIN members m ON m.id=ms.member_id"
        const val RECIPIENT_SELECT = "SELECT r.id,r.user_id,r.membership_id,u.name,r.team_id_at_creation,r.team_name_at_creation,ms.position,r.response,r.responded_at"
        val SUMMARY_SELECT = """SELECT a.id,a.generation_id,g.number,a.title,a.content,a.hyperlink,a.starts_at,a.deadline,
            (SELECT string_agg(ar.status,',' ORDER BY ar.status) FROM afterparty_invitation_roles ar WHERE ar.afterparty_id=a.id) roles,
            c.total,c.attending,c.not_attending"""
        val SUMMARY_FROM = """FROM afterparties a JOIN generations g ON g.id=a.generation_id
            CROSS JOIN LATERAL (SELECT count(*) total,count(*) FILTER(WHERE r.response='ATTENDING') attending,
                count(*) FILTER(WHERE r.response='NOT_ATTENDING') not_attending $RECIPIENT_FROM
                WHERE r.afterparty_id=a.id AND $LIVE_MEMBERSHIP) c"""
        val SUMMARY_SQL = "$SUMMARY_SELECT $SUMMARY_FROM"
        fun marks(size: Int) = List(size) { "?" }.joinToString(",")
        fun ts(value: Instant) = Timestamp.from(value)
        fun ResultSet.nullLong(column: String): Long? = getLong(column).takeUnless { wasNull() }
    }
}
