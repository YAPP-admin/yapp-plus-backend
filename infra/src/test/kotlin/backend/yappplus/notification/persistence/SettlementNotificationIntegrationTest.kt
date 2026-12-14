package backend.yappplus.notification.persistence

import backend.yappplus.afterparty.*
import backend.yappplus.afterparty.application.*
import backend.yappplus.afterparty.persistence.*
import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.*
import backend.yappplus.user.UserId
import backend.yappplus.user.persistence.JdbcUserWithdrawalAdapter
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes=[SettlementTestApplication::class],properties=["spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"])
@ApplyExtension(SpringExtension::class)
internal class SettlementNotificationIntegrationTest @Autowired constructor(
    port:SettlementPort,parties:AfterpartyPort,jdbc:JdbcTemplate,clock:SettlementTestClock,manager:PlatformTransactionManager,planner:SettlementNotificationPlanner,
):BehaviorSpec({
    fun fixture(ownerName: String? = null):Pair<SettlementFixture,SettlementRecord>{
        // Dispatcher and planner resolve globally; stop prior synthetic fixtures' future cycles as well.
        jdbc.update("UPDATE afterparty_settlement_recipients SET next_reminder_at=NULL")
        jdbc.update("UPDATE notification_jobs SET status='CANCELED',finalized_at=now() WHERE source='SETTLEMENT' AND status IN ('QUEUED','SENDING','SCHEDULED','RETRY_PENDING')")
        val f=settlementFixture(jdbc,parties,clock);if(ownerName != null) jdbc.update("UPDATE users SET name=? WHERE id=?", ownerName, f.users[0]);val r=port.create(SettlementCreateCommand(f.afterpartyId,f.users[0],f.input(f.recipients.drop(1).take(2).toSet()),byteArrayOf(1),emptyList()));f.users.drop(1).take(2).forEach{device(jdbc,it,clock.instant())};return f to r}
    fun dispatcher(crypto:GateTestProtector=GateTestProtector())=NotificationPersistenceAdapter(jdbc,crypto,NotificationSendSafetyPort{NotificationSafetyDecision.ALLOWED},manager,clock)
    fun withdraw(userId:Long)=JdbcUserWithdrawalAdapter(jdbc,manager,settlementCleanup=port as PostgresSettlementAdapter).withdraw(UserId(userId),clock.instant())
    given("첫 발송 전에 한 대상이 송금 완료를 표시한 정산") {
        then("최초 요청은 두 대상 모두에게 보내고 24시간 뒤 미송금자에게만 알린다") {
            val (f, r) = fixture("정산자")
            val sent = mutableListOf<PushMessage>()
            val worker = dispatcher()
            fun dispatch() = worker.dispatchDue(clock.instant(), 100, PushSenderPort { sent += it; PushResult.ACCEPTED })
            fun messages() = sent.filter { it.settlementId == r.settlementId }
            val title = jdbc.queryForObject("SELECT title FROM afterparties WHERE id=?", String::class.java, f.afterpartyId)!!
            val amount = r.amounts.perPersonAmount

            port.payment(f.afterpartyId, r.settlementId, f.users[1], SettlementPaymentStatus.PAID)
            dispatch()
            val requests = messages()
            requests.map { it.registrationToken }.sorted() shouldBe f.users.drop(1).take(2).map { "test-token-$it" }.sorted()
            requests.forEach {
                it.settlementKind shouldBe "CREATED"
                it.afterpartyId shouldBe f.afterpartyId
                it.payload shouldBe NotificationPushPayload("정산자님이 정산을 요청했어요", "$title · ${amount}원", NotificationNavigationTarget.SETTLEMENT)
            }

            clock.time.set(SETTLEMENT_BASE.plusSeconds(86_399))
            dispatch()
            messages().size shouldBe 2

            clock.time.set(SETTLEMENT_BASE.plusSeconds(86_400))
            dispatch()
            dispatch()
            val reminder = messages().drop(2).single()
            reminder.registrationToken shouldBe "test-token-${f.users[2]}"
            reminder.settlementKind shouldBe "REMINDER"
            reminder.afterpartyId shouldBe f.afterpartyId
            reminder.payload shouldBe NotificationPushPayload("보내지 않은 정산이 있어요", "$title · 정산자님에게 ${amount}원", NotificationNavigationTarget.SETTLEMENT)
        }
    }
    given("정산 푸시 전용 snapshot과 기존 목록 개인정보 경계") {
        then("요청·미송금 문구를 분리하고 정산자 탈퇴 때 새 snapshot도 비식별화한다") {
            val (f,r) = fixture()
            val oldContent = jdbc.queryForList("SELECT content FROM notification_jobs WHERE settlement_id=? ORDER BY id", String::class.java, r.settlementId)
            val sent = mutableListOf<PushMessage>()
            dispatcher().dispatchDue(clock.instant(), 100, PushSenderPort { sent += it; PushResult.ACCEPTED })
            sent.filter { it.settlementId == r.settlementId }.forEach {
                it.payload?.navigationTarget shouldBe NotificationNavigationTarget.SETTLEMENT
                (it.payload?.title?.endsWith("님이 정산을 요청했어요")) shouldBe true
                (it.payload?.body?.contains(" · ")) shouldBe true
            }
            jdbc.queryForList("SELECT content FROM notification_jobs WHERE settlement_id=? ORDER BY id", String::class.java, r.settlementId) shouldBe oldContent
            clock.time.set(clock.instant().plusSeconds(86400))
            planner.reconcile(clock.instant())
            val reminder = jdbc.queryForObject("SELECT push_title FROM notification_jobs WHERE settlement_id=? AND settlement_kind='REMINDER' LIMIT 1", String::class.java, r.settlementId)
            reminder shouldBe "보내지 않은 정산이 있어요"
            withdraw(f.users[0])
            jdbc.queryForList("SELECT push_title FROM notification_jobs WHERE settlement_id=?", String::class.java, r.settlementId).toSet() shouldBe setOf("사용할 수 없는 정산")
            jdbc.queryForList("SELECT push_body FROM notification_jobs WHERE settlement_id=?", String::class.java, r.settlementId).toSet() shouldBe setOf("탈퇴한 사용자의 정산입니다.")
            val count = sent.size
            dispatcher().dispatchDue(clock.instant(), 100, PushSenderPort { sent += it; PushResult.ACCEPTED })
            sent.size shouldBe count
        }
    }
    given("최대 길이의 유효 정산자 이름") {
        then("100자 이름으로 생성·금융수정 후에도 푸시 제목을 저장하고 전송한다") {
            val name = "가".repeat(100)
            val (f,r) = fixture(name)
            port.update(SettlementUpdateCommand(f.afterpartyId,r.settlementId,f.users[0],0,f.input(r.recipientIds).copy(amounts=SettlementAmounts(3,777)),byteArrayOf(1),false,emptyList()))
            val sent = mutableListOf<PushMessage>()
            dispatcher().dispatchDue(clock.instant(),100,PushSenderPort {
                backend.yappplus.notification.fcm.buildNotificationMessage(it)
                sent += it
                PushResult.ACCEPTED
            })
            val messages = sent.filter { it.settlementId == r.settlementId }
            messages.size shouldBe 2
            messages.forEach {
                it.payload?.title shouldBe "${name}님이 정산을 요청했어요"
                (it.payload?.body?.contains("777원")) shouldBe true
            }
        }
    }
    given("미래 정산 kind와 기존 운영 정리의 구분") {
        then("기존 금융 갱신·납부 정리는 미래 작업을 보존하지만 정산자 탈퇴는 비식별화한다") {
            val (f,r) = fixture()
            val definition = jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='notification_jobs'::regclass AND conname='ck_notification_jobs_source'", String::class.java)!!
            var future: Long? = null
            jdbc.execute("ALTER TABLE notification_jobs DROP CONSTRAINT ck_notification_jobs_source")
            try {
                future = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,title,content,target_role,status,created_at,source,
                    settlement_id,settlement_recipient_id,settlement_kind,settlement_activation_generation,settlement_reminder_generation,settlement_financial_version,push_title,push_body,navigation_target)
                    SELECT staff_id,idempotency_key||':future',request_fingerprint,title,content,target_role,'QUEUED',created_at,source,
                    settlement_id,settlement_recipient_id,'FUTURE_KIND',settlement_activation_generation,settlement_reminder_generation,settlement_financial_version,push_title,push_body,navigation_target
                    FROM notification_jobs WHERE settlement_id=? ORDER BY id LIMIT 1 RETURNING id""", Long::class.java, r.settlementId)!!
                fun snapshot() = jdbc.queryForObject("SELECT to_jsonb(j)::text FROM notification_jobs j WHERE id=?", String::class.java, future)
                val before = snapshot()
                port.update(SettlementUpdateCommand(f.afterpartyId,r.settlementId,f.users[0],0,f.input(r.recipientIds).copy(amounts=SettlementAmounts(3,888)),byteArrayOf(1),false,emptyList()))
                val recipient = jdbc.queryForObject("SELECT settlement_recipient_id FROM notification_jobs WHERE id=?", Long::class.java, future)!!
                planner.paymentChanged(r.settlementId,recipient,clock.instant())
                planner.current(requireNotNull(future)) shouldBe false
                snapshot() shouldBe before
                withdraw(f.users[0])
                jdbc.queryForObject("SELECT push_title FROM notification_jobs WHERE id=?", String::class.java, future) shouldBe "사용할 수 없는 정산"
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, future) shouldBe "CANCELED"
            } finally {
                future?.let { jdbc.update("DELETE FROM notification_jobs WHERE id=?", it) }
                jdbc.execute("ALTER TABLE notification_jobs ADD CONSTRAINT ck_notification_jobs_source $definition")
            }
        }
    }
    given("KMS복호화이후최종정산상태검사"){
        then("복호화 대기 중 송금 완료를 표시하면 이미 확보한 미송금 알림도 보내지 않는다"){
            val (f,r)=fixture()
            dispatcher().dispatchDue(clock.instant(),100,PushSenderPort{PushResult.ACCEPTED})
            clock.time.set(SETTLEMENT_BASE.plusSeconds(86_400))
            val started=CountDownLatch(1);val release=CountDownLatch(1);val once=AtomicBoolean()
            val crypto=GateTestProtector{token->
                if(token=="test-token-${f.users[1]}" && once.compareAndSet(false,true)){TransactionSynchronizationManager.isActualTransactionActive() shouldBe false;started.countDown();check(release.await(10,TimeUnit.SECONDS))}
            }
            val sent=mutableListOf<PushMessage>();val pool=Executors.newSingleThreadExecutor()
            try{val work=pool.submit{dispatcher(crypto).dispatchDue(clock.instant(),100,PushSenderPort{sent+=it;PushResult.ACCEPTED})}
                check(started.await(10,TimeUnit.SECONDS));port.payment(f.afterpartyId,r.settlementId,f.users[1],SettlementPaymentStatus.PAID)
                release.countDown();work.get(15,TimeUnit.SECONDS)
                sent.none{it.registrationToken=="test-token-${f.users[1]}"} shouldBe true
                sent.any{it.registrationToken=="test-token-${f.users[2]}"} shouldBe true
            }finally{release.countDown();pool.shutdownNow()}
        }
        then("복호화대기중금융수정하면이전금액을버리고동일delivery에서현재금액을다음claim한다"){
            val (f,r)=fixture();val started=CountDownLatch(1);val release=CountDownLatch(1);val once=AtomicBoolean()
            val crypto=GateTestProtector{token->if(token=="test-token-${f.users[1]}"&&once.compareAndSet(false,true)){started.countDown();check(release.await(10,TimeUnit.SECONDS))}}
            val sent=mutableListOf<PushMessage>();val pool=Executors.newSingleThreadExecutor()
            try{val work=pool.submit{dispatcher(crypto).dispatchDue(clock.instant(),100,PushSenderPort{sent+=it;PushResult.ACCEPTED})}
                check(started.await(10,TimeUnit.SECONDS))
                port.update(SettlementUpdateCommand(f.afterpartyId,r.settlementId,f.users[0],0,f.input(r.recipientIds).copy(amounts=SettlementAmounts(9,777)),byteArrayOf(1),false,emptyList()))
                release.countDown();work.get(15,TimeUnit.SECONDS)
                dispatcher().dispatchDue(clock.instant(),100,PushSenderPort{sent+=it;PushResult.ACCEPTED})
                sent.filter{it.registrationToken=="test-token-${f.users[1]}"}.single().content.contains("777원") shouldBe true
            }finally{release.countDown();pool.shutdownNow()}
        }
    }
    given("조정게이트와암묵적FK잠금"){
        then("실제delivery행을잡은worker뒤에서탈퇴가게이트를기다리고ONDELETESETNULL까지교착없이완료한다"){
            val (f,r)=fixture();dispatcher().dispatchDue(clock.instant(),100,PushSenderPort{PushResult.ACCEPTED})
            val delivery=jdbc.queryForObject("SELECT d.id FROM notification_deliveries d JOIN notification_recipients n ON n.id=d.recipient_id WHERE n.user_id=? ORDER BY d.id LIMIT 1",Long::class.java,f.users[1])!!
            val job=jdbc.queryForObject("SELECT job_id FROM notification_deliveries WHERE id=?",Long::class.java,delivery)!!
            val held=CountDownLatch(1);val release=CountDownLatch(1);val pid=AtomicInteger();val pool=Executors.newFixedThreadPool(2)
            try{val worker=pool.submit{TransactionTemplate(manager).execute{
                NotificationMutationGate.worker(jdbc);pid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!)
                jdbc.queryForList("SELECT id FROM notification_deliveries WHERE id=? FOR UPDATE",delivery);held.countDown();check(release.await(10,TimeUnit.SECONDS))
                jdbc.update("UPDATE notification_jobs SET accepted_count=accepted_count WHERE id=?",job)
            }}
                check(held.await(10,TimeUnit.SECONDS));val actor=pool.submit{withdraw(f.users[1])}
                awaitGateWaiter(jdbc,pid.get(),"ShareLock")
                release.countDown();worker.get(10,TimeUnit.SECONDS);actor.get(10,TimeUnit.SECONDS)
                jdbc.queryForObject("SELECT registration_id FROM notification_deliveries WHERE id=?",Long::class.java,delivery) shouldBe null
                port.detail(f.afterpartyId,r.settlementId,f.users[0]).debtorCount shouldBe 1
            }finally{release.countDown();pool.shutdownNow()}
        }
        then("탈퇴가User를잡으면리마인더는User앞의공유게이트순서를지켜새inboxFK교착을만들지않는다"){
            val (f,r)=fixture();clock.time.set(SETTLEMENT_BASE.plusSeconds(86400))
            val held=CountDownLatch(1);val release=CountDownLatch(1);val pid=AtomicInteger();val pool=Executors.newFixedThreadPool(2)
            try{val actor=pool.submit{TransactionTemplate(manager).execute{
                NotificationMutationGate.actor(jdbc);pid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!)
                jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",f.users[1]);held.countDown();check(release.await(10,TimeUnit.SECONDS));withdraw(f.users[1])
            }}
                check(held.await(10,TimeUnit.SECONDS));val reminder=pool.submit{planner.reconcile(clock.instant())}
                awaitBlockedPid(jdbc,pid.get())
                release.countDown();actor.get(10,TimeUnit.SECONDS);reminder.get(15,TimeUnit.SECONDS)
                jdbc.queryForObject("SELECT count(*) FROM notification_jobs j JOIN afterparty_settlement_recipients r ON r.id=j.settlement_recipient_id WHERE j.settlement_id=? AND r.user_id=? AND j.settlement_kind='REMINDER'",Int::class.java,r.settlementId,f.users[1]) shouldBe 0
            }finally{release.countDown();pool.shutdownNow()}
        }
    }
    given("긴장애후리마인더복구"){
        then("지난미발송주기를무효화해최신미납안내한건만발송한다"){
            val (f,r)=fixture();dispatcher().dispatchDue(clock.instant(),100,PushSenderPort{PushResult.ACCEPTED})
            clock.time.set(SETTLEMENT_BASE.plusSeconds(86400));planner.reconcile(clock.instant())
            clock.time.set(SETTLEMENT_BASE.plusSeconds(86400*3));planner.reconcile(clock.instant())
            val sent=mutableListOf<PushMessage>();dispatcher().dispatchDue(clock.instant(),100,PushSenderPort{sent+=it;PushResult.ACCEPTED})
            sent.filter{it.settlementId==r.settlementId && it.settlementKind=="REMINDER"}.size shouldBe 2
        }
    }
})
private class GateTestProtector(val before:(String)->Unit={}):NotificationTokenProtector{
    override fun encrypt(value:String)=value.toByteArray()
    override fun decrypt(value:ByteArray):String=String(value).also(before)
    override fun digest(value:String):DigestPair{val d=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)};return DigestPair(d,null)}
}
private fun device(jdbc:JdbcTemplate,userId:Long,now:Instant){
    val session=UUID.randomUUID();val access=UUID.randomUUID().toString();val refresh=UUID.randomUUID().toString();val digest=java.security.MessageDigest.getInstance("SHA-256").digest(userId.toString().toByteArray()).joinToString(""){"%02x".format(it)}
    jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",session,userId,access,refresh,Timestamp.from(now.plusSeconds(86400*100)),Timestamp.from(now.plusSeconds(86400*100)))
    jdbc.update("INSERT INTO notification_device_registrations(user_id,session_id,installation_digest,token_digest,installation_ciphertext,token_ciphertext,platform,updated_at) VALUES (?,?,?,?,?,?,'IOS',?)",userId,session,digest,digest,byteArrayOf(1),"test-token-$userId".toByteArray(),Timestamp.from(now))
}
private fun awaitGateWaiter(jdbc:JdbcTemplate,holder:Int,mode:String){
    val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8)
    while(System.nanoTime()<end){
        val seen=jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND classid=17380 AND objid=147 AND objsubid=2 AND mode=? AND NOT granted AND ?=ANY(pg_blocking_pids(pid))",Int::class.java,mode,holder)!!
        if(seen>0)return
        Thread.sleep(10)
    };error("Expected gate contention was not observed")
}
private fun awaitBlockedPid(jdbc:JdbcTemplate,holder:Int){
    val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8)
    while(System.nanoTime()<end){if(jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted AND ?=ANY(pg_blocking_pids(pid))",Int::class.java,holder)!!>0)return;Thread.sleep(10)}
    error("Expected user-row contention was not observed")
}
