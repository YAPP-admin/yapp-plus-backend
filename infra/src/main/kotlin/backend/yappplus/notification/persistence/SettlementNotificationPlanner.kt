package backend.yappplus.notification.persistence

import org.springframework.jdbc.core.JdbcTemplate
import backend.yappplus.notification.application.NotificationPushPolicy
import org.springframework.stereotype.Component
import java.security.MessageDigest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant

/** Mutation paths already hold the settlement root. Worker guards below never lock business rows. */
@Component
class SettlementNotificationPlanner(private val jdbc:JdbcTemplate,manager:PlatformTransactionManager) {
    private val plannerTransactions=TransactionTemplate(manager).apply { propagationBehavior=TransactionDefinition.PROPAGATION_REQUIRES_NEW }
    fun created(settlementId:Long,userId:Long,now:Instant) {
        val id=jdbc.query("SELECT id FROM afterparty_settlement_recipients WHERE settlement_id=? AND user_id=? AND removed_at IS NULL",{rs,_->rs.getLong(1)},settlementId,userId).singleOrNull()?:return
        enqueue(settlementId,id,"CREATED",now,now)
    }
    fun paymentChanged(settlementId:Long,recipientId:Long,now:Instant) {
        // Payment changes invalidate pending reminders for this recipient.
        jdbc.update("""UPDATE notification_jobs SET status='CANCELED',finalized_at=? WHERE ${NotificationJobSupport.sql()} AND source='SETTLEMENT' AND settlement_id=?
            AND settlement_recipient_id=? AND settlement_kind='REMINDER'
            AND status NOT IN ('COMPLETED','PARTIALLY_FAILED','CANCELED')""",ts(now),settlementId,recipientId)
    }
    fun refresh(settlementId:Long,now:Instant) {
        val jobs=jdbc.query("SELECT id FROM notification_jobs WHERE ${NotificationJobSupport.sql()} AND source='SETTLEMENT' AND settlement_id=? ORDER BY id FOR UPDATE",{rs,_->rs.getLong(1)},settlementId)
        jobs.forEach { id ->
            val data=data(id)
            if(data==null || !data.active) jdbc.update("UPDATE notification_jobs SET status='CANCELED',finalized_at=? WHERE id=?",ts(now),id)
            else {
                val text=messages(data.title,data.name,data.amount,data.kind)
                val push=NotificationPushPolicy.settlement(data.title,data.name,data.amount,data.kind)
                jdbc.update("""UPDATE notification_jobs SET push_title=?,push_body=? WHERE id=? AND push_title IS NOT NULL
                    AND status IN ('SCHEDULED','QUEUED','SENDING','RETRY_PENDING')""",push.title,push.body,id)
                jdbc.update("UPDATE notification_jobs SET title=?,content=?,settlement_financial_version=? WHERE id=?",text.first,text.second,data.financialVersion,id)
            }
        }
    }
    fun reconcile(now:Instant) {
        val roots=jdbc.query("""SELECT DISTINCT s.id FROM afterparty_settlements s JOIN afterparty_settlement_recipients r ON r.settlement_id=s.id
            WHERE s.disabled_at IS NULL AND r.removed_at IS NULL AND r.payment_status='UNPAID' AND r.next_reminder_at<=? ORDER BY s.id""",{rs,_->rs.getLong(1)},ts(now))
        roots.forEach { id -> plannerTransactions.executeWithoutResult {
            NotificationMutationGate.actor(jdbc)
            val prepared=jdbc.query("""SELECT r.id,r.user_id,r.membership_id,r.afterparty_recipient_id FROM afterparty_settlement_recipients r
                WHERE r.settlement_id=? AND r.removed_at IS NULL AND r.payment_status='UNPAID' AND r.next_reminder_at<=? ORDER BY r.id""",
                {rs,_->longArrayOf(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4))},id,ts(now))
            val owner=jdbc.query("SELECT creator_user_id,creator_membership_id,creator_recipient_id FROM afterparty_settlements WHERE id=? AND disabled_at IS NULL",
                {rs,_->longArrayOf(0,rs.getLong(1),rs.getLong(2),rs.getLong(3))},id).singleOrNull()?:return@executeWithoutResult
            val people=prepared+listOf(owner)
            people.map { it[1] }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",it) }
            people.map { it[2] }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM memberships WHERE id=? FOR UPDATE",it) }
            people.map { it[3] }.filter { it > 0 }.distinct().sorted().forEach { jdbc.queryForList("SELECT id FROM afterparty_recipients WHERE id=? FOR UPDATE",it) }
            jdbc.queryForList("SELECT id FROM afterparty_settlements WHERE id=? FOR UPDATE",id)
            prepared.forEach { candidate ->
                val recipient=candidate[0]
                val due=jdbc.query("""SELECT next_reminder_at FROM afterparty_settlement_recipients WHERE id=? AND removed_at IS NULL
                    AND payment_status='UNPAID' AND next_reminder_at<=? FOR UPDATE""",{rs,_->rs.getTimestamp(1).toInstant()},recipient,ts(now)).singleOrNull()
                if(due!=null && eligibleRecipient(recipient)) {
                    jdbc.update("UPDATE afterparty_settlement_recipients SET reminder_generation=reminder_generation+1 WHERE id=?",recipient)
                    jdbc.update("UPDATE notification_jobs SET status='CANCELED',finalized_at=? WHERE source='SETTLEMENT' AND settlement_recipient_id=? AND settlement_kind='REMINDER' AND status NOT IN ('COMPLETED','PARTIALLY_FAILED','CANCELED')",ts(now),recipient)
                    enqueue(id,recipient,"REMINDER",due,now)
                    jdbc.update("UPDATE afterparty_settlement_recipients SET next_reminder_at=? WHERE id=?",ts(now.plusSeconds(86400)),recipient)
                }
            }
        } }
    }
    fun directUser(jobId:Long):Long? = data(jobId)?.takeIf { it.active }?.userId
    fun current(jobId:Long,financialVersion:Long?=null):Boolean = data(jobId)?.let {
        it.active && (financialVersion==null || it.financialVersion==financialVersion)
    }?:false
    fun currentVersion(jobId:Long):Long?=data(jobId)?.takeIf { it.active }?.financialVersion
    private fun eligibleRecipient(id:Long):Boolean = jdbc.queryForObject("""SELECT count(*) FROM afterparty_settlement_recipients r
        JOIN afterparty_settlements s ON s.id=r.settlement_id JOIN users u ON u.id=r.user_id JOIN memberships ms ON ms.id=r.membership_id
        JOIN users owner ON owner.id=s.creator_user_id JOIN memberships oms ON oms.id=s.creator_membership_id
        WHERE r.id=? AND r.removed_at IS NULL AND r.payment_status='UNPAID' AND s.disabled_at IS NULL
        AND u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND owner.deleted_at IS NULL AND oms.status<>'WITHDRAWN'""",Int::class.java,id)==1
    private fun enqueue(settlementId:Long,recipientId:Long,kind:String,dueAt:Instant,now:Instant) {
        val seed=jdbc.query("""SELECT s.financial_version,s.per_person_amount,p.title,u.name,r.user_id,r.activation_generation,r.reminder_generation
            FROM afterparty_settlements s JOIN afterparties p ON p.id=s.afterparty_id JOIN users u ON u.id=s.creator_user_id
            JOIN afterparty_settlement_recipients r ON r.settlement_id=s.id WHERE s.id=? AND r.id=? AND s.disabled_at IS NULL AND r.removed_at IS NULL""",
            {rs,_->Seed(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getLong(5),rs.getLong(6),rs.getLong(7))},settlementId,recipientId).singleOrNull()?:return
        val key="settlement:$settlementId:$recipientId:${seed.activation}:$kind:${if(kind=="REMINDER") "${seed.reminder}:$dueAt" else "0"}"
        val digest=MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString(""){"%02x".format(it)}
        val text=messages(seed.title,seed.name,seed.amount,kind)
        val push=NotificationPushPolicy.settlement(seed.title,seed.name,seed.amount,kind)
        val job=jdbc.query("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,title,content,target_role,status,created_at,source,
            settlement_id,settlement_recipient_id,settlement_kind,settlement_activation_generation,settlement_reminder_generation,settlement_financial_version,push_title,push_body,navigation_target)
            VALUES (NULL,?,?,?,?,'ALL_USERS','QUEUED',?,'SETTLEMENT',?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING id""",{rs,_->rs.getLong(1)},"settlement:$digest",digest,text.first,text.second,ts(now),settlementId,recipientId,kind,seed.activation,seed.reminder,seed.financial,push.title,push.body,push.navigationTarget.name).singleOrNull()?:return
        // Inbox insertion belongs to the creating transaction, not the later FCM result.
        jdbc.update("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) ON CONFLICT DO NOTHING",job,seed.userId,ts(now))
        jdbc.update("INSERT INTO notification_status_history(job_id,status,changed_at) VALUES (?,'QUEUED',?)",job,ts(now))
    }
    private fun data(jobId:Long):Data?=jdbc.query("""SELECT s.financial_version,p.title,owner.name,s.per_person_amount,j.settlement_kind,r.user_id,
        (s.disabled_at IS NULL AND r.removed_at IS NULL AND u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND owner.deleted_at IS NULL AND oms.status<>'WITHDRAWN'
         AND r.activation_generation=j.settlement_activation_generation
         AND (j.settlement_kind='CREATED' OR (j.settlement_kind='REMINDER' AND r.payment_status='UNPAID'
              AND r.reminder_generation=j.settlement_reminder_generation))) active
        FROM notification_jobs j JOIN afterparty_settlements s ON s.id=j.settlement_id JOIN afterparties p ON p.id=s.afterparty_id
        JOIN afterparty_settlement_recipients r ON r.id=j.settlement_recipient_id JOIN users u ON u.id=r.user_id
        JOIN memberships ms ON ms.id=r.membership_id JOIN users owner ON owner.id=s.creator_user_id JOIN memberships oms ON oms.id=s.creator_membership_id
        WHERE ${NotificationJobSupport.sql("j")} AND j.id=? AND j.source='SETTLEMENT'""",{rs,_->Data(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getLong(4),rs.getString(5),rs.getLong(6),rs.getBoolean(7))},jobId).singleOrNull()
    private fun messages(title:String,name:String,amount:Long,kind:String):Pair<String,String> =
        (if(kind=="CREATED") "$title 정산이 등록됐어요." else "${title}에 정산을 완료하지 않았어요.") to
        (if(kind=="CREATED") "${name}에게 ${amount}원을 정산해 주세요." else "${name}에게 ${amount}원을 정산해야해요.")
    private fun ts(at:Instant)=Timestamp.from(at)
    private data class Seed(val financial:Long,val amount:Long,val title:String,val name:String,val userId:Long,val activation:Long,val reminder:Long)
    private data class Data(val financialVersion:Long,val title:String,val name:String,val amount:Long,val kind:String,val userId:Long,val active:Boolean)
}
