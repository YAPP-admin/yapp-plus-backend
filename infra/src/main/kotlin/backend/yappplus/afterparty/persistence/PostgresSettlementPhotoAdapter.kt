package backend.yappplus.afterparty.persistence

import backend.yappplus.afterparty.application.*
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Repository
class PostgresSettlementPhotoAdapter(private val jdbc: JdbcTemplate, manager: PlatformTransactionManager,
    private val clock: Clock) : SettlementPhotoPort {
    private val tx = TransactionTemplate(manager)
    override fun reserve(afterpartyId: Long,userId: Long,settlementId: Long?,key: String,contentType: String,bytes: Long,checksum: String,until: Instant): Long = guarded {
        requireNotNull(tx.execute {
            jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",userId)
            authorize(afterpartyId,userId,settlementId)
            if (settlementId == null) jdbc.requireSettlementOpen(afterpartyId, clock, lockDeadline = true)
            jdbc.queryForObject("""INSERT INTO settlement_image_uploads(image_key,owner_user_id,afterparty_id,content_type,size_bytes,checksum_sha256,reserved_until)
                VALUES (?,?,?,?,?,?,?) RETURNING id""",Long::class.java,key,userId,afterpartyId,contentType,bytes,checksum,ts(until))!!
        })
    }
    override fun reservations(afterpartyId: Long,userId: Long,settlementId: Long?,ids: List<Long>): List<SettlementPhotoReservation> = guarded {
        authorize(afterpartyId,userId,settlementId)
        if(ids.isEmpty()) return@guarded emptyList()
        val rows = jdbc.query("""SELECT * FROM settlement_image_uploads WHERE afterparty_id=? AND owner_user_id=? AND id IN (${ids.joinToString(","){"?"}}) AND removed_at IS NULL
            AND (settlement_id IS NULL OR settlement_id=?)""",{rs,_->SettlementPhotoReservation(rs.getLong("id"),rs.getString("image_key"),userId,afterpartyId,
            rs.getString("content_type"),rs.getLong("size_bytes"),rs.getString("checksum_sha256"),rs.getTimestamp("reserved_until").toInstant(),
            (rs.getObject("settlement_id")as? Number)?.toLong(),rs.getString("verified_version"),rs.getTimestamp("expires_at")?.toInstant(),false)},afterpartyId,userId,*ids.toTypedArray(),settlementId)
        if(rows.size!=ids.size) throw SettlementNotFoundException()
        ids.map { id -> rows.first { it.imageId==id } }
    }
    override fun claimCleanup(now: Instant,limit: Int): List<SettlementPhotoDeletion> = guarded {
        requireNotNull(tx.execute {
            // Never touch settlement roots here: retention has its own upload/job lock graph.
            val due = jdbc.query("""SELECT id FROM settlement_image_uploads WHERE
                (expires_at<=? OR (settlement_id IS NULL AND reserved_until<=?)) AND removed_at IS NULL ORDER BY id FOR UPDATE SKIP LOCKED LIMIT ?""",
                {rs,_->rs.getLong(1)},ts(now),ts(now),limit)
            due.forEach { id ->
                jdbc.update("UPDATE settlement_image_uploads SET removed_at=? WHERE id=?",ts(now),id)
                jdbc.update("INSERT INTO settlement_image_deletion_jobs(image_id,next_retry_at) VALUES (?,?) ON CONFLICT DO NOTHING",id,ts(now))
            }
            val jobs = jdbc.query("""SELECT j.image_id,u.image_key FROM settlement_image_deletion_jobs j JOIN settlement_image_uploads u ON u.id=j.image_id
                WHERE j.completed_at IS NULL AND j.next_retry_at<=? AND (j.lease_until IS NULL OR j.lease_until<=?)
                ORDER BY j.image_id FOR UPDATE OF j SKIP LOCKED LIMIT ?""",{rs,_->rs.getLong(1) to rs.getString(2)},ts(now),ts(now),limit)
            jobs.map { (id,key) -> val lease=UUID.randomUUID()
                jdbc.update("UPDATE settlement_image_deletion_jobs SET lease_owner=?,lease_until=?,attempts=attempts+1 WHERE image_id=?",lease,ts(now.plusSeconds(300)),id)
                SettlementPhotoDeletion(id,key,lease,now)
            }
        })
    }
    override fun finishCleanup(candidate: SettlementPhotoDeletion,now: Instant,success: Boolean) = guarded {
        tx.executeWithoutResult {
            val until = jdbc.queryForObject("SELECT reserved_until FROM settlement_image_uploads WHERE id=? FOR UPDATE",Timestamp::class.java,candidate.imageId)!!.toInstant()
            val complete = success && candidate.sweepStartedAt>=until
            val changed = jdbc.update("""UPDATE settlement_image_deletion_jobs SET completed_at=?,next_retry_at=?,lease_owner=NULL,lease_until=NULL
                WHERE image_id=? AND lease_owner=?""",if(complete)ts(now)else null,ts(if(success) maxOf(until.plusSeconds(1),now.plusSeconds(60)) else now.plusSeconds(60)),candidate.imageId,candidate.lease)
            if(success && changed==1) jdbc.update("UPDATE settlement_image_uploads SET deleted_at=? WHERE id=?",ts(now),candidate.imageId)
        }
    }
    private fun authorize(afterpartyId:Long,userId:Long,settlementId:Long?) {
        val count = if(settlementId==null) jdbc.queryForObject("""SELECT count(*) FROM afterparty_recipients r JOIN users u ON u.id=r.user_id
            JOIN memberships ms ON ms.id=r.membership_id JOIN members m ON m.id=ms.member_id
            WHERE r.afterparty_id=? AND r.user_id=? AND u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND m.review_status='APPROVED'""",Int::class.java,afterpartyId,userId)
        else jdbc.queryForObject("""SELECT count(*) FROM afterparty_settlements s JOIN users u ON u.id=s.creator_user_id JOIN memberships ms ON ms.id=s.creator_membership_id
            WHERE s.id=? AND s.afterparty_id=? AND s.creator_user_id=? AND s.disabled_at IS NULL AND u.deleted_at IS NULL AND ms.status<>'WITHDRAWN'""",Int::class.java,settlementId,afterpartyId,userId)
        if(count!=1) throw SettlementNotFoundException()
    }
    private fun ts(at:Instant)=Timestamp.from(at)
    private fun <T> guarded(block:()->T):T = try { block() } catch(e:DataAccessException){throw SettlementUnavailableException(e)} catch(e:TransactionException){throw SettlementUnavailableException(e)}
}
