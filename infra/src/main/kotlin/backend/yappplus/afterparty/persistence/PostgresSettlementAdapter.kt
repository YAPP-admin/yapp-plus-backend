package backend.yappplus.afterparty.persistence

import backend.yappplus.afterparty.*
import backend.yappplus.afterparty.application.*
import backend.yappplus.notification.persistence.SettlementNotificationPlanner
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementSetter
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
class PostgresSettlementAdapter(private val jdbc: JdbcTemplate, manager: PlatformTransactionManager, private val clock: Clock,
    private val notifications: SettlementNotificationPlanner) : SettlementPort {
    private val reads = TransactionTemplate(manager).apply { isReadOnly=true; isolationLevel=TransactionDefinition.ISOLATION_REPEATABLE_READ }
    private val writes = TransactionTemplate(manager).apply { isolationLevel=TransactionDefinition.ISOLATION_READ_COMMITTED }

    override fun participants(afterpartyId: Long, userId: Long, afterId: Long?, limit: Int?, settlementId: Long?): SettlementPeoplePage = read {
        val creator = partyPerson(afterpartyId,userId)
        if (settlementId != null) { if(!record(afterpartyId,settlementId,userId).isMe) throw SettlementForbiddenException() }
        else if (creator.response != "ATTENDING") throw SettlementForbiddenException()
        if (afterId == null) {
            val people = candidatePeople(afterpartyId, userId, limit = limit)
            return@read SettlementPeoplePage(withCandidateGenerations(people), null)
        }
        val args = mutableListOf<Any>(afterpartyId,userId)
        args.add(afterId)
        val cursor = " AND r.id>?"
        val limitSql = limit?.let { args.add(it + 1); " LIMIT ?" }.orEmpty()
        val people = jdbc.query("$PERSON_SELECT $PARTY_FROM WHERE r.afterparty_id=? AND r.user_id<>? AND r.response='ATTENDING' AND $LIVE $cursor ORDER BY r.id$limitSql",
            { rs,_ -> SettlementPerson(rs.getLong("id"),rs.getLong("user_id"),rs.getLong("membership_id"),rs.getString("name"),
                rs.getObject("team_id_at_creation")?.let { (it as Number).toLong() },rs.getString("team_name_at_creation"),rs.getString("position")?.let(Position::valueOf)) },*args.toTypedArray())
        val items = limit?.let(people::take) ?: people
        SettlementPeoplePage(withCandidateGenerations(items), items.lastOrNull()?.recipientId?.takeIf { people.size > items.size })
    }

    private fun withCandidateGenerations(people: List<SettlementPerson>): List<SettlementPerson> {
        if (people.isEmpty()) return people
        val userIds = people.map { it.userId }.distinct().toTypedArray()
        val generationsByUser = jdbc.query(
            """SELECT DISTINCT ms.user_id, ms.generation_id
                FROM memberships ms
                JOIN members m ON m.id=ms.member_id AND m.user_id=ms.user_id
                WHERE ms.user_id = ANY (?) AND ms.status<>'WITHDRAWN' AND m.review_status='APPROVED'
                ORDER BY ms.user_id, ms.generation_id""",
            PreparedStatementSetter { statement ->
                statement.setArray(1, statement.connection.createArrayOf("bigint", userIds))
            },
            { rs, _ -> rs.getLong("user_id") to rs.getLong("generation_id") },
        ).groupBy({ it.first }, { it.second })
        return people.map { person -> person.copy(generationIds = generationsByUser[person.userId].orEmpty()) }
    }
    override fun create(command: SettlementCreateCommand): SettlementRecord = write {
        val requested = requestedTargets(command.afterpartyId, command.userId, command.input)
        val creator = partyPerson(command.afterpartyId,command.userId)
        lockPeople(requested+creator)
        val owner = partyPerson(command.afterpartyId,command.userId)
        if (owner.response != "ATTENDING") throw SettlementForbiddenException()
        val targets = requestedTargets(command.afterpartyId, command.userId, command.input)
        require(targets.none { it.userId==command.userId }) { "The creator cannot be a debtor." }
        targets.forEach { if (!it.live) throw SettlementForbiddenException() }
        val now = now()
        command.input.amounts.receivable(targets.size)
        val id = jdbc.queryForObject("""INSERT INTO afterparty_settlements(afterparty_id,creator_recipient_id,creator_user_id,creator_membership_id,total_amount,per_person_amount,bank,encrypted_account_payload,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id""",Long::class.java,command.afterpartyId,checkNotNull(owner.id),owner.userId,owner.membershipId,
            command.input.amounts.totalAmount,command.input.amounts.perPersonAmount,command.input.bank.name,command.encryptedAccount,ts(now),ts(now))!!
        targets.forEach { addTarget(id,command.afterpartyId,it,now) }
        attachPhotos(id,command.afterpartyId,command.userId,command.input.imageIds,command.inspected)
        targets.forEach { notifications.created(id,it.userId,now) }
        record(command.afterpartyId,id,command.userId)
    }
    override fun list(afterpartyId: Long, userId: Long, anchor: SettlementAnchor?, limit: Int?): SettlementListPage = read {
        if (jdbc.queryForList("""SELECT 1 FROM afterparty_settlement_recipients
            WHERE afterparty_id=? AND user_id=? AND removed_at IS NULL LIMIT 1""", afterpartyId, userId).isEmpty()) {
            partyPerson(afterpartyId,userId)
        }
        val args = mutableListOf<Any>(afterpartyId,userId,userId)
        val cursor = anchor?.let {
            args.add(ts(it.createdAt))
            args.add(it.id)
            " AND (s.created_at,s.id)<(?,?)"
        }.orEmpty()
        val pageLimit = limit?.let {
            args.add(it + 1)
            " LIMIT ?"
        }.orEmpty()
        val ids = jdbc.query("""SELECT s.id FROM afterparty_settlements s
            JOIN users owner ON owner.id=s.creator_user_id AND owner.deleted_at IS NULL
            JOIN memberships owner_ms ON owner_ms.id=s.creator_membership_id AND owner_ms.status<>'WITHDRAWN'
            WHERE s.afterparty_id=? AND s.disabled_at IS NULL AND (s.creator_user_id=? OR EXISTS
            (SELECT 1 FROM afterparty_settlement_recipients sr JOIN users u ON u.id=sr.user_id JOIN memberships ms ON ms.id=sr.membership_id
             WHERE sr.settlement_id=s.id AND sr.user_id=? AND sr.removed_at IS NULL AND u.deleted_at IS NULL AND ms.status<>'WITHDRAWN'))
            $cursor ORDER BY s.created_at DESC,s.id DESC$pageLimit""",{rs,_->rs.getLong(1)},*args.toTypedArray())
        val items = (limit?.let(ids::take) ?: ids).map { record(afterpartyId, it, userId) }
        val nextAnchor = if (limit != null && ids.size > limit) {
            items.last().let { SettlementAnchor(it.createdAt, it.settlementId) }
        } else {
            null
        }
        SettlementListPage(items, nextAnchor)
    }
    override fun detail(afterpartyId: Long,settlementId: Long,userId: Long,ownerOnly: Boolean): SettlementRecord = read {
        record(afterpartyId,settlementId,userId).also { if (ownerOnly && !it.isMe) throw SettlementForbiddenException() }
    }
    override fun update(command: SettlementUpdateCommand): SettlementRecord = write {
        val before = record(command.afterpartyId,command.settlementId,command.userId)
        if (!before.isMe) throw SettlementForbiddenException()
        val people = requestedTargets(command.afterpartyId, command.userId, command.input) +
            storedTargets(command.settlementId) + partyPerson(command.afterpartyId,command.userId)
        lockPeople(people)
        lockRoot(command.settlementId)
        val current = record(command.afterpartyId,command.settlementId,command.userId)
        if (current.revision!=command.expectedRevision) throw SettlementRevisionConflictException()
        if (command.input.recipientUserIds == null && current.recipientIds.size != current.recipientUserIds.size) {
            throw IllegalArgumentException("Use recipientUserIds to edit this settlement.")
        }
        val targets = requestedTargets(command.afterpartyId, command.userId, command.input)
        val targetUserIds = targets.map { it.userId }.toSet()
        val added = targets.filter { it.userId !in current.recipientUserIds }
        added.forEach { if (!it.live) throw SettlementForbiddenException() }
        val changed = command.accountChanged || current.bank!=command.input.bank || current.amounts!=command.input.amounts || current.recipientUserIds!=targetUserIds
        if (!SettlementPolicy.canEditFinancialFields(changed,current.paidCount)) throw SettlementFinancialEditLockedException()
        val photoChanged = current.photos.map { it.imageId } != command.input.imageIds
        if (!changed && !photoChanged) return@write current
        command.input.amounts.receivable(targets.size)
        val now = now()
        jdbc.update("""UPDATE afterparty_settlements SET total_amount=?,per_person_amount=?,bank=?,encrypted_account_payload=?,revision=revision+1,
            financial_version=financial_version+?,updated_at=? WHERE id=?""",command.input.amounts.totalAmount,command.input.amounts.perPersonAmount,
            command.input.bank.name,command.encryptedAccount,if(changed)1 else 0,ts(now),command.settlementId)
        (current.recipientUserIds-targetUserIds).forEach { id -> jdbc.update("""UPDATE afterparty_settlement_recipients SET removed_at=?,activation_generation=activation_generation+1,
            reminder_generation=reminder_generation+1,next_reminder_at=NULL WHERE settlement_id=? AND user_id=? AND removed_at IS NULL""",ts(now),command.settlementId,id) }
        added.forEach { addTarget(command.settlementId,command.afterpartyId,it,now) }
        if (photoChanged) attachPhotos(command.settlementId,command.afterpartyId,command.userId,command.input.imageIds,command.inspected)
        jdbc.update("INSERT INTO afterparty_settlement_change_histories(settlement_id,actor_user_id,revision,changed_fields,changed_at) VALUES (?,?,?,?,?)",
            command.settlementId,command.userId,current.revision+1,if(changed)"FINANCIAL,TARGETS" else "PHOTOS",ts(now))
        if (changed) notifications.refresh(command.settlementId,now)
        added.forEach { notifications.created(command.settlementId,it.userId,now) }
        record(command.afterpartyId,command.settlementId,command.userId)
    }
    override fun payment(afterpartyId: Long,settlementId: Long,userId: Long,status: SettlementPaymentStatus): SettlementPaymentResult = write {
        val before = record(afterpartyId,settlementId,userId)
        if (before.isMe) throw SettlementForbiddenException()
        lockPeople(storedTargets(settlementId).filter { it.userId == userId } + partyPerson(afterpartyId,before.creatorId))
        lockRoot(settlementId)
        val current = record(afterpartyId,settlementId,userId)
        if (current.isMe) throw SettlementForbiddenException()
        val row = jdbc.query("""SELECT id,payment_status,status_changed_at,activation_generation FROM afterparty_settlement_recipients
            WHERE settlement_id=? AND user_id=? AND removed_at IS NULL FOR UPDATE""",{rs,_-> PaymentRow(rs.getLong(1),SettlementPaymentStatus.valueOf(rs.getString(2)),rs.getTimestamp(3).toInstant(),rs.getLong(4))},settlementId,userId).singleOrNull() ?: throw SettlementNotFoundException()
        if(row.status==status) return@write SettlementPaymentResult(settlementId,row.id,row.status,row.at)
        val now = now()
        jdbc.update("""UPDATE afterparty_settlement_recipients SET payment_status=?,status_changed_at=?,reminder_generation=reminder_generation+1,next_reminder_at=? WHERE id=?""",
            status.name,ts(now),if(status==SettlementPaymentStatus.UNPAID)ts(SettlementPolicy.nextReminder(now)) else null,row.id)
        jdbc.update("INSERT INTO afterparty_settlement_payment_histories(recipient_id,actor_user_id,previous_status,status,changed_at,activation_generation) VALUES (?,?,?,?,?,?)",
            row.id,userId,row.status.name,status.name,ts(now),row.activation)
        notifications.paymentChanged(settlementId,row.id,now)
        SettlementPaymentResult(settlementId,row.id,status,now)
    }
    override fun recipients(afterpartyId: Long,settlementId: Long,userId: Long,status: SettlementPaymentStatus,afterId: Long?,limit: Int): SettlementPeoplePage = read {
        if(!record(afterpartyId,settlementId,userId).isMe) throw SettlementForbiddenException()
        val args = mutableListOf<Any>(settlementId,status.name)
        val cursor = afterId?.let { args.add(it);" AND sr.id>?" }.orEmpty();args.add(limit+1)
        val rows = jdbc.query("""SELECT sr.id,sr.user_id,sr.membership_id,u.name,CASE WHEN r.id IS NULL THEN t.id ELSE r.team_id_at_creation END,
            CASE WHEN r.id IS NULL THEN t.name ELSE r.team_name_at_creation END,ms.position,sr.payment_status,sr.status_changed_at
            FROM afterparty_settlement_recipients sr LEFT JOIN afterparty_recipients r ON r.id=sr.afterparty_recipient_id
            JOIN users u ON u.id=sr.user_id JOIN memberships ms ON ms.id=sr.membership_id JOIN members m ON m.id=ms.member_id
            LEFT JOIN teams t ON t.id=ms.team_id AND t.deleted_at IS NULL
            WHERE sr.settlement_id=? AND sr.payment_status=? AND sr.removed_at IS NULL AND $LIVE $cursor ORDER BY sr.id LIMIT ?""",
            {rs,_->SettlementPerson(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),(rs.getObject(5)as? Number)?.toLong(),rs.getString(6),rs.getString(7)?.let(Position::valueOf),SettlementPaymentStatus.valueOf(rs.getString(8)),rs.getTimestamp(9).toInstant())},*args.toTypedArray())
        SettlementPeoplePage(rows.take(limit),rows.take(limit).lastOrNull()?.recipientId?.takeIf { rows.size>limit })
    }
    /** Called inside the existing withdrawal transaction after its User/membership locks. */
    internal fun withdraw(userId: Long,now: Instant) {
        val ids=jdbc.query("""SELECT s.id FROM afterparty_settlements s WHERE s.creator_user_id=? OR EXISTS
            (SELECT 1 FROM afterparty_settlement_recipients r WHERE r.settlement_id=s.id AND r.user_id=? AND r.removed_at IS NULL)
            ORDER BY s.id FOR UPDATE""",{rs,_->rs.getLong(1)},userId,userId)
        ids.forEach { id ->
            val creator=jdbc.queryForObject("SELECT creator_user_id FROM afterparty_settlements WHERE id=?",Long::class.java,id)!!
            if(creator==userId) {
                jdbc.update("UPDATE afterparty_settlements SET disabled_at=COALESCE(disabled_at,?),encrypted_account_payload=NULL,revision=revision+1,updated_at=? WHERE id=?",ts(now),ts(now),id)
                jdbc.update("UPDATE afterparty_settlement_recipients SET next_reminder_at=NULL,reminder_generation=reminder_generation+1 WHERE settlement_id=?",id)
                jdbc.update("""UPDATE notification_jobs SET status='CANCELED',finalized_at=?,title='사용할 수 없는 정산',content='탈퇴한 사용자의 정산입니다.',
                    push_title=CASE WHEN push_title IS NOT NULL THEN '사용할 수 없는 정산' ELSE NULL END,
                    push_body=CASE WHEN push_body IS NOT NULL THEN '탈퇴한 사용자의 정산입니다.' ELSE NULL END
                    WHERE source='SETTLEMENT' AND settlement_id=?""",ts(now),id)
            } else {
                jdbc.update("UPDATE afterparty_settlements SET revision=revision+1,updated_at=? WHERE id=?",ts(now),id)
                jdbc.update("""UPDATE afterparty_settlement_recipients SET removed_at=?,activation_generation=activation_generation+1,
                    reminder_generation=reminder_generation+1,next_reminder_at=NULL WHERE settlement_id=? AND user_id=? AND removed_at IS NULL""",ts(now),id,userId)
                jdbc.update("""UPDATE notification_jobs SET status='CANCELED',finalized_at=? WHERE source='SETTLEMENT' AND settlement_id=?
                    AND settlement_recipient_id IN (SELECT id FROM afterparty_settlement_recipients WHERE settlement_id=? AND user_id=?)""",ts(now),id,id,userId)
            }
        }
        val photos=jdbc.query("SELECT id FROM settlement_image_uploads WHERE owner_user_id=? AND removed_at IS NULL ORDER BY id FOR UPDATE",{rs,_->rs.getLong(1)},userId)
        photos.forEach { imageId ->
            jdbc.update("UPDATE settlement_image_uploads SET removed_at=? WHERE id=?",ts(now),imageId)
            jdbc.update("INSERT INTO settlement_image_deletion_jobs(image_id,next_retry_at) VALUES (?,?) ON CONFLICT(image_id) DO UPDATE SET next_retry_at=EXCLUDED.next_retry_at,completed_at=NULL",imageId,ts(now))
        }
    }

    private fun record(afterpartyId: Long,id: Long,userId: Long): SettlementRecord {
        val row = jdbc.query("""SELECT s.*,u.name FROM afterparty_settlements s JOIN users u ON u.id=s.creator_user_id
            JOIN memberships ms ON ms.id=s.creator_membership_id JOIN members m ON m.id=ms.member_id
            WHERE s.id=? AND s.afterparty_id=? AND s.disabled_at IS NULL AND $LIVE""",{rs,_-> RootRow(rs.getLong("creator_user_id"),rs.getString("name"),
            SettlementAmounts(rs.getLong("total_amount"),rs.getLong("per_person_amount")),SettlementBank.valueOf(rs.getString("bank")),rs.getBytes("encrypted_account_payload"),rs.getLong("revision"),rs.getTimestamp("created_at").toInstant())},id,afterpartyId).singleOrNull() ?: throw SettlementNotFoundException()
        val people = jdbc.query("""SELECT sr.afterparty_recipient_id,sr.user_id,sr.payment_status,sr.status_changed_at FROM afterparty_settlement_recipients sr
            JOIN users u ON u.id=sr.user_id JOIN memberships ms ON ms.id=sr.membership_id JOIN members m ON m.id=ms.member_id
            WHERE sr.settlement_id=? AND sr.removed_at IS NULL AND $LIVE ORDER BY sr.id""",{rs,_->DetailRecipient((rs.getObject(1) as? Number)?.toLong(), rs.getLong(2), SettlementPaymentStatus.valueOf(rs.getString(3)), rs.getTimestamp(4).toInstant())},id)
        val own = row.creator==userId
        val mine = people.firstOrNull { it.userId==userId }
        if(!own && mine==null) throw SettlementNotFoundException()
        row.amounts.receivable(people.size)
        val photos = jdbc.query("SELECT id,image_key,verified_version,registered_at,expires_at FROM settlement_image_uploads WHERE settlement_id=? AND removed_at IS NULL ORDER BY display_order,id",
            {rs,_->SettlementPhoto(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getTimestamp(4)?.toInstant(),rs.getTimestamp(5)?.toInstant())},id)
        return SettlementRecord(id,afterpartyId,row.creator,row.name,own,row.amounts,row.bank,row.account,people.size,people.count { it.paymentStatus==SettlementPaymentStatus.PAID },mine?.paymentStatus,row.created,row.revision,people.mapNotNull { it.afterpartyRecipientId }.toSet(),photos,
            statusChangedAt = mine?.statusChangedAt.takeUnless { own },
            recipientUserIds = people.map { it.userId }.toSet())
    }
    private fun addTarget(id: Long,afterpartyId: Long,p: PartyPerson,now: Instant) {
        jdbc.update("""INSERT INTO afterparty_settlement_recipients(settlement_id,afterparty_id,afterparty_recipient_id,user_id,membership_id,status_changed_at,added_at,next_reminder_at)
            VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(settlement_id,user_id) DO UPDATE SET afterparty_recipient_id=EXCLUDED.afterparty_recipient_id, membership_id=EXCLUDED.membership_id,
            removed_at=NULL,payment_status='UNPAID',status_changed_at=EXCLUDED.status_changed_at,
            added_at=EXCLUDED.added_at,next_reminder_at=EXCLUDED.next_reminder_at,activation_generation=afterparty_settlement_recipients.activation_generation+1,
            reminder_generation=afterparty_settlement_recipients.reminder_generation+1""",id,afterpartyId,p.id,p.userId,p.membershipId,ts(now),ts(now),ts(SettlementPolicy.nextReminder(now)))
    }
    private fun attachPhotos(id: Long,afterpartyId: Long,userId: Long,ids: List<Long>,inspected: List<SettlementInspectedPhoto>) {
        require(ids.size==inspected.size && ids.toSet()==inspected.map { it.imageId }.toSet())
        // Lock retained, removed and newly attached images in one global order, then sample time.
        val rows = jdbc.query("""SELECT id,settlement_id,verified_version,reserved_until,owner_user_id,afterparty_id,removed_at
            FROM settlement_image_uploads WHERE (settlement_id=? AND removed_at IS NULL)
            OR id IN (${if(ids.isEmpty()) "NULL" else ids.joinToString(","){"?"}}) ORDER BY id FOR UPDATE""",
            {rs,_-> ImageAttachment(rs.getLong(1),(rs.getObject(2)as? Number)?.toLong(),rs.getString(3),rs.getTimestamp(4).toInstant(),
                rs.getLong(5),rs.getLong(6),rs.getTimestamp(7)!=null)},id,*ids.toTypedArray())
        val now = now()
        ids.forEach { imageId ->
            val row = rows.singleOrNull { it.id==imageId && it.owner==userId && it.party==afterpartyId && !it.removed } ?: throw SettlementNotFoundException()
            if(row.settlement!=null && row.settlement!=id) throw SettlementNotFoundException()
            if(row.version==null) require(row.reservedUntil>now) { "Upload reservation expired." }
            if(row.version!=null) require(row.version==inspected.first { it.imageId==imageId }.versionId)
        }
        rows.filter { it.settlement==id && !it.removed && it.id !in ids }.forEach { row ->
            jdbc.update("UPDATE settlement_image_uploads SET removed_at=? WHERE id=?",ts(now),row.id)
            jdbc.update("INSERT INTO settlement_image_deletion_jobs(image_id,next_retry_at) VALUES (?,?) ON CONFLICT(image_id) DO UPDATE SET next_retry_at=EXCLUDED.next_retry_at,completed_at=NULL",row.id,ts(now))
        }
        val expiry = now.atZone(ZoneOffset.UTC).plusMonths(6).toInstant()
        ids.forEachIndexed { order,imageId ->
            jdbc.update("""UPDATE settlement_image_uploads SET settlement_id=?,verified_version=?,display_order=?,registered_at=COALESCE(registered_at,?),expires_at=COALESCE(expires_at,?) WHERE id=?""",
                id,inspected.first { it.imageId==imageId }.versionId,order,ts(now),ts(expiry),imageId)
        }
    }
    private data class ImageAttachment(val id:Long,val settlement:Long?,val version:String?,val reservedUntil:Instant,val owner:Long,val party:Long,val removed:Boolean)
    private fun partyPerson(afterpartyId: Long,userId: Long): PartyPerson = jdbc.query("SELECT r.id,r.user_id,r.membership_id,r.response,($LIVE) live $PARTY_FROM WHERE r.afterparty_id=? AND r.user_id=? AND $LIVE",
        {rs,_->PartyPerson(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),rs.getBoolean(5))},afterpartyId,userId).singleOrNull() ?: throw SettlementNotFoundException()
    private fun requestedTargets(afterpartyId: Long, actorId: Long, input: SettlementInput): List<PartyPerson> {
        val userIds = input.recipientUserIds
        val targets = if (userIds == null) partyPersons(afterpartyId, input.recipientIds) else {
            require(actorId !in userIds) { "The creator cannot be a debtor." }
            if (userIds.isEmpty()) return emptyList()
            candidatePeople(afterpartyId, actorId, userIds).map {
                PartyPerson(it.recipientId, it.userId, it.membershipId, response = "", live = true)
            }.also { if (it.size != userIds.size) throw SettlementNotFoundException() }
        }
        require(targets.none { it.userId == actorId }) { "The creator cannot be a debtor." }
        return targets
    }

    private fun candidatePeople(afterpartyId: Long, actorId: Long, userIds: Set<Long>? = null, limit: Int? = null): List<SettlementPerson> {
        val args = mutableListOf<Any>(afterpartyId, actorId)
        val filter = userIds?.let {
            args.addAll(it)
            " AND u.id IN (${it.joinToString(",") { "?" }})"
        }.orEmpty()
        val limitSql = limit?.let { args.add(it); " LIMIT ?" }.orEmpty()
        return jdbc.query("""SELECT r.id, u.id, ms.id, u.name,
            CASE WHEN r.id IS NULL THEN t.id ELSE r.team_id_at_creation END,
            CASE WHEN r.id IS NULL THEN t.name ELSE r.team_name_at_creation END, ms.position
            FROM afterparties a CROSS JOIN users u
            JOIN members m ON m.user_id=u.id AND m.review_status='APPROVED'
            JOIN LATERAL (
                SELECT ms.* FROM memberships ms JOIN generations g ON g.id=ms.generation_id
                WHERE ms.user_id=u.id AND ms.member_id=m.id AND ms.status<>'WITHDRAWN'
                ORDER BY (ms.generation_id=a.generation_id) DESC, g.number DESC, ms.id DESC LIMIT 1
            ) ms ON TRUE
            LEFT JOIN afterparty_recipients r ON r.afterparty_id=a.id AND r.user_id=u.id AND r.membership_id=ms.id
            LEFT JOIN teams t ON t.id=ms.team_id AND t.deleted_at IS NULL
            WHERE a.id=? AND u.id<>? AND u.deleted_at IS NULL $filter ORDER BY u.id$limitSql""",
            { rs, _ -> SettlementPerson((rs.getObject(1) as? Number)?.toLong(), rs.getLong(2), rs.getLong(3),
                rs.getString(4), (rs.getObject(5) as? Number)?.toLong(), rs.getString(6), rs.getString(7)?.let(Position::valueOf)) },
            *args.toTypedArray())
    }

    private fun storedTargets(settlementId: Long): List<PartyPerson> = jdbc.query(
        """SELECT afterparty_recipient_id,user_id,membership_id FROM afterparty_settlement_recipients
            WHERE settlement_id=? AND removed_at IS NULL""",
        { rs, _ -> PartyPerson((rs.getObject(1) as? Number)?.toLong(), rs.getLong(2), rs.getLong(3), "", true) },
        settlementId)

    private fun partyPersons(afterpartyId: Long,ids: Set<Long>): List<PartyPerson> {
        if(ids.isEmpty()) return emptyList()
        val rows = jdbc.query("SELECT r.id,r.user_id,r.membership_id,r.response,($LIVE) live $PARTY_FROM WHERE r.afterparty_id=? AND r.id IN (${ids.joinToString(","){"?"}})",
            {rs,_->PartyPerson(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),rs.getBoolean(5))},afterpartyId,*ids.toTypedArray())
        if(rows.size!=ids.size) throw SettlementNotFoundException()
        return rows
    }
    private fun lockPeople(people: List<PartyPerson>) {
        people.map { it.userId }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",it) }
        people.map { it.membershipId }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM memberships WHERE id=? FOR UPDATE",it) }
        people.mapNotNull { it.id }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM afterparty_recipients WHERE id=? FOR UPDATE",it) }
    }
    private fun lockRoot(id: Long) { jdbc.queryForList("SELECT id FROM afterparty_settlements WHERE id=? FOR UPDATE",id) }
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    private fun <T:Any> read(block:()->T):T = tx(reads,block)
    private fun <T:Any> write(block:()->T):T = tx(writes) { backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc); block() }
    private fun <T:Any> tx(template:TransactionTemplate,block:()->T):T = try { requireNotNull(template.execute { block() }) }
    catch(e:DataAccessException){throw SettlementUnavailableException(e)} catch(e:TransactionException){throw SettlementUnavailableException(e)}
    private data class PartyPerson(val id:Long?,val userId:Long,val membershipId:Long,val response:String,val live:Boolean)
    private data class RootRow(val creator:Long,val name:String,val amounts:SettlementAmounts,val bank:SettlementBank,val account:ByteArray,val revision:Long,val created:Instant)
    private data class DetailRecipient(val afterpartyRecipientId: Long?, val userId: Long,
        val paymentStatus: SettlementPaymentStatus, val statusChangedAt: Instant)
    private data class PaymentRow(val id:Long,val status:SettlementPaymentStatus,val at:Instant,val activation:Long)
    private companion object {
        const val LIVE="u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND m.review_status='APPROVED'"
        const val PARTY_FROM="FROM afterparty_recipients r JOIN users u ON u.id=r.user_id JOIN memberships ms ON ms.id=r.membership_id JOIN members m ON m.id=ms.member_id"
        const val PERSON_SELECT="SELECT r.id,r.user_id,r.membership_id,u.name,r.team_id_at_creation,r.team_name_at_creation,ms.position"
        fun ts(value:Instant)=Timestamp.from(value)
    }
}
