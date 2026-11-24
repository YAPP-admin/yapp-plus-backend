package backend.yappplus.afterparty.persistence

import backend.yappplus.afterparty.application.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes=[SettlementTestApplication::class],properties=["spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"])
@ApplyExtension(SpringExtension::class)
internal class PostgresSettlementPhotoAdapterIntegrationTest @Autowired constructor(
    port:SettlementPort,photos:SettlementPhotoPort,parties:AfterpartyPort,jdbc:JdbcTemplate,clock:SettlementTestClock,manager:PlatformTransactionManager,
):BehaviorSpec({
    fun reserve(f:SettlementFixture,until:Instant=clock.instant().plusSeconds(300))=photos.reserve(f.afterpartyId,f.users[0],null,"afterparty/settlements/${UUID.randomUUID()}","image/png",8,"A".repeat(43)+"=",until)
    fun create(f:SettlementFixture,image:Long)=port.create(SettlementCreateCommand(f.afterpartyId,f.users[0],f.input(setOf(f.recipients[1])).copy(imageIds=listOf(image)),byteArrayOf(1),listOf(SettlementInspectedPhoto(image,"version-1"))))
    given("첨부사진의 소유권과 최초 등록 기준 보관기한"){
        then("등록부터6개월을보존하고만료정리후에도금융정보수정은가능하다"){
            val f=settlementFixture(jdbc,parties,clock);val image=reserve(f)
            clock.time.set(SETTLEMENT_BASE.plusSeconds(60));val record=create(f,image)
            val expires=clock.instant().atZone(ZoneOffset.UTC).plusMonths(6).toInstant()
            record.photos.single().expiresAt shouldBe expires
            val other=settlementFixture(jdbc,parties,clock)
            shouldThrow<SettlementNotFoundException>{photos.reservations(f.afterpartyId,other.users[0],null,listOf(image))}
            clock.time.set(expires)
            val job=photos.claimCleanup(clock.instant(),100).single{it.imageId==image}
            photos.finishCleanup(job,clock.instant(),true)
            port.detail(f.afterpartyId,record.settlementId,f.users[0]).photos.size shouldBe 0
            port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],0,f.input(record.recipientIds),byteArrayOf(1),false,emptyList())).amounts.totalAmount shouldBe 1L
            shouldThrow<SettlementNotFoundException>{photos.reservations(f.afterpartyId,f.users[0],record.settlementId,listOf(image))}
        }
        then("삭제사진은즉시숨기고기존PUTURL만료후에다시삭제하여재생성을정리한다"){
            val f=settlementFixture(jdbc,parties,clock);val until=clock.instant().plusSeconds(300);val image=reserve(f,until);val record=create(f,image)
            port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],0,f.input(record.recipientIds),byteArrayOf(1),false,emptyList()))
            port.detail(f.afterpartyId,record.settlementId,f.users[0]).photos shouldBe emptyList()
            val first=photos.claimCleanup(clock.instant(),100).single{it.imageId==image};photos.finishCleanup(first,until.plusSeconds(1),true)
            jdbc.queryForObject("SELECT completed_at IS NULL FROM settlement_image_deletion_jobs WHERE image_id=?",Boolean::class.java,image) shouldBe true
            clock.time.set(until.plusSeconds(61));val retry=photos.claimCleanup(clock.instant(),100).single{it.imageId==image};photos.finishCleanup(retry,clock.instant(),false)
            clock.time.set(clock.instant().plusSeconds(60));val last=photos.claimCleanup(clock.instant(),100).single{it.imageId==image};photos.finishCleanup(last,clock.instant(),true)
            jdbc.queryForObject("SELECT completed_at IS NOT NULL FROM settlement_image_deletion_jobs WHERE image_id=?",Boolean::class.java,image) shouldBe true
        }
        then("이미지행잠금을기다리는동안예약이만료되면전체생성을롤백한다"){
            val f=settlementFixture(jdbc,parties,clock);val image=reserve(f);val held=CountDownLatch(1);val release=CountDownLatch(1);val pid=AtomicInteger();val pool=Executors.newFixedThreadPool(2)
            try{
                val holder=pool.submit{TransactionTemplate(manager).executeWithoutResult{pid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!);jdbc.queryForList("SELECT id FROM settlement_image_uploads WHERE id=? FOR UPDATE",image);held.countDown();check(release.await(10,TimeUnit.SECONDS))}}
                check(held.await(10,TimeUnit.SECONDS))
                val creator=pool.submit<Boolean>{shouldThrow<IllegalArgumentException>{create(f,image)};true}
                val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8)
                while(jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted AND ?=ANY(pg_blocking_pids(pid))",Int::class.java,pid.get())==0){check(System.nanoTime()<end);Thread.sleep(10)}
                clock.time.set(SETTLEMENT_BASE.plusSeconds(301));release.countDown();holder.get(10,TimeUnit.SECONDS);creator.get(10,TimeUnit.SECONDS) shouldBe true
                jdbc.queryForObject("SELECT count(*) FROM afterparty_settlements WHERE afterparty_id=?",Int::class.java,f.afterpartyId) shouldBe 0
                jdbc.queryForObject("SELECT settlement_id IS NULL FROM settlement_image_uploads WHERE id=?",Boolean::class.java,image) shouldBe true
            }finally{release.countDown();pool.shutdownNow()}
        }
        then("미사용예약도만료되면삭제대상으로선정한다"){
            val f=settlementFixture(jdbc,parties,clock);val image=reserve(f)
            clock.time.set(SETTLEMENT_BASE.plusSeconds(300));photos.claimCleanup(clock.instant(),100).any{it.imageId==image} shouldBe true
        }
    }
})
