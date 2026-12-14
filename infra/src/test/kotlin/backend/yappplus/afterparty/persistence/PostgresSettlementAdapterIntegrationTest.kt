package backend.yappplus.afterparty.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.afterparty.*
import backend.yappplus.afterparty.application.*
import backend.yappplus.notification.persistence.SettlementNotificationPlanner
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest(classes=[SettlementTestApplication::class],properties=["spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"])
@ApplyExtension(SpringExtension::class)
internal class PostgresSettlementAdapterIntegrationTest @Autowired constructor(
    port:SettlementPort,afterparties:AfterpartyPort,jdbc:JdbcTemplate,clock:SettlementTestClock,planner:SettlementNotificationPlanner,
):BehaviorSpec({
    fun create(f:SettlementFixture,people:Set<Long> = f.recipients.drop(1).take(2).toSet())=
        port.create(SettlementCreateCommand(f.afterpartyId,f.users[0],f.input(people),byteArrayOf(1,2,3),emptyList()))
    given("확정된 Afterparty 참석자와 신규 정산"){
        then("어댑터는 마감 전 생성을 거절하고 마감 시각부터 총액과 인당금액을 그대로 저장한다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            clock.time.set(SETTLEMENT_BASE.minusNanos(1000))
            shouldThrow<SettlementVotingOpenException> { create(f) }
            port.list(f.afterpartyId, f.users[0], null, 20).items shouldBe emptyList()
            clock.time.set(SETTLEMENT_BASE)
            val first=create(f)
            first.amounts.totalAmount shouldBe 1L
            first.amounts.perPersonAmount shouldBe 100L
            first.amounts.receivable(first.debtorCount) shouldBe 200L
            first.debtorCount shouldBe 2
            clock.time.set(SETTLEMENT_BASE.plusSeconds(10000))
            create(f).afterpartyId shouldBe f.afterpartyId
            port.list(f.afterpartyId,f.users[0],null,20).items.size shouldBe 2
            port.list(f.afterpartyId,f.users[1],null,20).items.size shouldBe 2
            port.list(f.afterpartyId,f.users[3],null,20).items.size shouldBe 0
            shouldThrow<SettlementNotFoundException>{port.detail(f.afterpartyId,first.settlementId,f.users[3])}
            shouldThrow<SettlementForbiddenException>{port.detail(f.afterpartyId,first.settlementId,f.users[1],true)}
            shouldThrow<SettlementForbiddenException>{port.payment(f.afterpartyId,first.settlementId,f.users[0],SettlementPaymentStatus.PAID)}
        }
        then("참석응답이바뀌어도기존 정산 접근을 유지하고 불참 응답자도 새 정산 대상으로 추가한다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            val record=create(f)
            afterparties.update(UpdateAfterpartyCommand(f.afterpartyId, "뒤풀이", "내용",
                SETTLEMENT_BASE.plusSeconds(3600), SETTLEMENT_BASE.plusSeconds(60)))
            afterparties.respond(f.afterpartyId,f.users[0],AfterpartyResponse.NOT_ATTENDING)
            afterparties.respond(f.afterpartyId,f.users[1],AfterpartyResponse.NOT_ATTENDING)
            port.detail(f.afterpartyId,record.settlementId,f.users[1]).debtorCount shouldBe 2
            port.participants(f.afterpartyId,f.users[0],null,20,record.settlementId).items.none{it.userId==f.users[0]} shouldBe true
            val input=f.input(record.recipientIds).copy(amounts=SettlementAmounts(7,120))
            val changed=port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],record.revision,input,byteArrayOf(1,2,3),false,emptyList()))
            changed.amounts.totalAmount shouldBe 7L
            afterparties.respond(f.afterpartyId,f.users[3],AfterpartyResponse.NOT_ATTENDING)
            val expanded = port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],changed.revision,
                input.copy(recipientIds=input.recipientIds+f.recipients[3]),byteArrayOf(1,2,3),false,emptyList()))
            expanded.debtorCount shouldBe 3
        }
    }
    given("본인납부표시와정산전체수정"){
        then("현재납부자가있으면금융수정만거절하며동일PUT는revision과시각을유지한다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            val record=create(f)
            val paid=port.payment(f.afterpartyId,record.settlementId,f.users[1],SettlementPaymentStatus.PAID)
            clock.time.set(SETTLEMENT_BASE.plusSeconds(5))
            port.payment(f.afterpartyId,record.settlementId,f.users[1],SettlementPaymentStatus.PAID).statusChangedAt shouldBe paid.statusChangedAt
            val same=port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],record.revision,f.input(record.recipientIds),byteArrayOf(1,2,3),false,emptyList()))
            same.revision shouldBe 0L
            shouldThrow<SettlementFinancialEditLockedException>{port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],record.revision,
                f.input(record.recipientIds).copy(amounts=SettlementAmounts(999,200)),byteArrayOf(1,2,3),false,emptyList()))}
            port.payment(f.afterpartyId,record.settlementId,f.users[1],SettlementPaymentStatus.UNPAID)
            val changed=port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],record.revision,
                f.input(record.recipientIds).copy(amounts=SettlementAmounts(999,200)),byteArrayOf(1,2,3),false,emptyList()))
            changed.revision shouldBe 1L
            changed.amounts.totalAmount shouldBe 999L
            shouldThrow<SettlementRevisionConflictException>{port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],0,f.input(record.recipientIds),byteArrayOf(1,2,3),false,emptyList()))}
        }
        then("제거후재추가에도대상ID와FK를보존하고미납세대및24시간기한을갱신한다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            val record=create(f)
            val debtorId=jdbc.queryForObject("SELECT id FROM afterparty_settlement_recipients WHERE settlement_id=? AND user_id=?",Long::class.java,record.settlementId,f.users[1])!!
            val removed=port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],0,f.input(setOf(f.recipients[2])),byteArrayOf(1,2,3),false,emptyList()))
            jdbc.queryForObject("SELECT count(*) FROM afterparty_settlement_recipients WHERE id=? AND removed_at IS NOT NULL",Int::class.java,debtorId) shouldBe 1
            shouldThrow<SettlementNotFoundException>{port.detail(f.afterpartyId,record.settlementId,f.users[1])}
            clock.time.set(SETTLEMENT_BASE.plusSeconds(30))
            port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],removed.revision,f.input(record.recipientIds),byteArrayOf(1,2,3),false,emptyList()))
            jdbc.queryForObject("SELECT id FROM afterparty_settlement_recipients WHERE settlement_id=? AND user_id=?",Long::class.java,record.settlementId,f.users[1]) shouldBe debtorId
            jdbc.queryForObject("SELECT next_reminder_at FROM afterparty_settlement_recipients WHERE id=?",Timestamp::class.java,debtorId)!!.toInstant() shouldBe SETTLEMENT_BASE.plusSeconds(86430)
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE settlement_recipient_id=? AND settlement_kind='CREATED'",Int::class.java,debtorId) shouldBe 2
        }
    }
    given("생성알림과24시간미납리마인드"){
        then("생성즉시대상자별앱기록을남기고24시간간격을중복없이처리한다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            val record=create(f)
            fun jobs()=jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE settlement_id=?",Int::class.java,record.settlementId)!!
            jobs() shouldBe 2
            jdbc.queryForObject("SELECT count(*) FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE settlement_id=?)",Int::class.java,record.settlementId) shouldBe 2
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(86399));jobs() shouldBe 2
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(86400));jobs() shouldBe 4
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(86400));jobs() shouldBe 4
            clock.time.set(SETTLEMENT_BASE.plusSeconds(86401))
            port.payment(f.afterpartyId,record.settlementId,f.users[1],SettlementPaymentStatus.PAID)
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(172800));jobs() shouldBe 5
            clock.time.set(SETTLEMENT_BASE.plusSeconds(172801))
            port.payment(f.afterpartyId,record.settlementId,f.users[1],SettlementPaymentStatus.UNPAID)
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(259200));jobs() shouldBe 6
            planner.reconcile(SETTLEMENT_BASE.plusSeconds(259201));jobs() shouldBe 7
        }
        then("금융수정은기존논리알림ID를유지하며아직미발송인금액만최신값으로바꾼다"){
            val f=settlementFixture(jdbc,afterparties,clock)
            val record=create(f)
            val ids=jdbc.queryForList("SELECT id FROM notification_jobs WHERE settlement_id=? ORDER BY id",Long::class.java,record.settlementId)
            jdbc.update("UPDATE notification_jobs SET push_title=NULL,push_body=NULL,navigation_target=NULL WHERE id=?", ids.first())
            port.update(SettlementUpdateCommand(f.afterpartyId,record.settlementId,f.users[0],0,f.input(record.recipientIds).copy(amounts=SettlementAmounts(3,777)),byteArrayOf(1,2,3),false,emptyList()))
            jdbc.queryForList("SELECT id FROM notification_jobs WHERE settlement_id=? ORDER BY id",Long::class.java,record.settlementId) shouldBe ids
            jdbc.queryForList("SELECT content FROM notification_jobs WHERE settlement_id=?",String::class.java,record.settlementId).all{it?.contains("777원")==true} shouldBe true
            jdbc.queryForObject("SELECT push_body FROM notification_jobs WHERE id=?",String::class.java,ids.first()) shouldBe null
            jdbc.queryForList("SELECT push_body FROM notification_jobs WHERE settlement_id=? AND id<>?",String::class.java,record.settlementId,ids.first()).all { it?.contains("777원") == true } shouldBe true
            jdbc.queryForList("SELECT settlement_financial_version FROM notification_jobs WHERE settlement_id=?",Long::class.java,record.settlementId).toSet() shouldBe setOf(1L)
        }
    }
})
internal val SETTLEMENT_BASE=Instant.parse("2035-01-01T00:00:00Z")
internal class SettlementTestClock:Clock(){val time=AtomicReference(SETTLEMENT_BASE);override fun instant()=time.get();override fun getZone():ZoneId=ZoneOffset.UTC;override fun withZone(zone:ZoneId):Clock=this}
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresSettlementAdapter::class,PostgresAfterpartyAdapter::class,PostgresSettlementPhotoAdapter::class,SettlementNotificationPlanner::class)
internal class SettlementTestApplication{
    @Bean @ServiceConnection fun postgres()=PostgreSQLContainer("postgres:17-alpine")
    @Bean fun clock()=SettlementTestClock()
}
internal data class SettlementFixture(val afterpartyId:Long,val generationId:Long,val users:List<Long>,val recipients:List<Long>){
    fun input(ids:Set<Long>)=SettlementInput(SettlementBank.HANA,SettlementAccount("001-234","테스트예금주"),SettlementAmounts(1,100),ids,emptyList())
}
private val settlementSequence=AtomicInteger(92000)
internal fun settlementFixture(jdbc:JdbcTemplate,parties:AfterpartyPort,clock:SettlementTestClock,count:Int=4):SettlementFixture{
    clock.time.set(SETTLEMENT_BASE.minusSeconds(3600))
    val n=settlementSequence.incrementAndGet();val date=LocalDate.of(2800,1,1).plusDays((n-92000L)*2)
    val generation=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'정산 기수',?,?) RETURNING id",Long::class.java,n,date,date.plusDays(1))!!
    val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id",Long::class.java,"settlement-$n")!!
    val users=(1..count).map{
        val x=settlementSequence.incrementAndGet()
        val user=jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id",Long::class.java,"정산회원$x","+8210$x","settlement-$x")!!
        val member=jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now()) RETURNING id",Long::class.java,user)!!
        jdbc.update("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER','SERVER',now(),now())",user,member,generation)
        user
    }
    val party=parties.create(CreateAfterpartyCommand(generation,staff,AfterpartyDefinition("뒤풀이","내용",SETTLEMENT_BASE.plusSeconds(3600),SETTLEMENT_BASE,setOf(AfterpartyInvitationRole.PLAYER))))
    users.forEach{parties.respond(party.afterpartyId,it,AfterpartyResponse.ATTENDING)}
    clock.time.set(SETTLEMENT_BASE)
    val recipients=users.map{jdbc.queryForObject("SELECT id FROM afterparty_recipients WHERE afterparty_id=? AND user_id=?",Long::class.java,party.afterpartyId,it)!!}
    return SettlementFixture(party.afterpartyId,generation,users,recipients)
}
