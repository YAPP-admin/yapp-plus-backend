package backend.yappplus.afterparty.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.afterparty.*
import backend.yappplus.afterparty.application.*
import backend.yappplus.user.Position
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
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest(classes = [AfterpartyTestApplication::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
class PostgresAfterpartyAdapterIntegrationTest @Autowired constructor(
    port: AfterpartyPort, jdbc: JdbcTemplate, clock: AfterpartyTestClock, transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    given("생성 당시 역할과 팀을 확정하는 Afterparty") {
        then("대상·역할·팀은 고정하고 이름·직군은 현재 값이며 탈퇴자는 접근·집계에서 제외한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            p.counts.totalCount shouldBe 4
            port.preview(f.generationId, setOf(AfterpartyInvitationRole.PLAYER)) shouldBe 2
            val initial = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, null, 20).page.items
            val first = initial.first { it.userId == f.users[0] }
            jdbc.update("UPDATE users SET name='새 이름' WHERE id=?", f.users[0])
            jdbc.update("UPDATE teams SET name='바뀐 팀',deleted_at=now() WHERE id=?", f.teamId)
            jdbc.update("UPDATE memberships SET status='OB',position='PM',team_id=NULL WHERE user_id=?", f.users[0])
            val updated = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, null, 20).page.items.first { it.userId == f.users[0] }
            updated.name shouldBe "새 이름"
            updated.position shouldBe Position.PM
            updated.teamName shouldBe "원래 팀"
            port.appDetail(p.afterpartyId, f.users[0]).response shouldBe AfterpartyResponse.UNANSWERED
            val newUser = insertMember(jdbc, f.generationId, f.staffId, "PLAYER", null)
            shouldThrow<AfterpartyNotFoundException> { port.appDetail(p.afterpartyId, newUser) }
            val groups = port.groups(p.afterpartyId)
            groups.map { it.kind }.toSet() shouldBe AfterpartyGroupKind.entries.toSet()
            groups.sumOf { it.counts.totalCount } shouldBe 4
            groups.single { it.kind == AfterpartyGroupKind.STAFF }.counts.totalCount shouldBe 1
            jdbc.update("UPDATE memberships SET status='WITHDRAWN',withdrawn_at=now(),status_changed_at=now() WHERE user_id=?", f.users[0])
            jdbc.update("UPDATE users SET name=NULL,phone_number=NULL,oidc_subject=NULL,deleted_at=now() WHERE id=?", f.users[0])
            shouldThrow<AfterpartyNotFoundException> { port.appDetail(p.afterpartyId, f.users[0]) }
            shouldThrow<AfterpartyNotFoundException> { port.adminRespond(p.afterpartyId, first.recipientId, f.staffId, AfterpartyResponse.ATTENDING) }
            port.adminDetail(p.afterpartyId).counts.totalCount shouldBe 3
            port.groups(p.afterpartyId).sumOf { it.counts.totalCount } shouldBe 3
        }
        then("다섯 초대 역할을 모두 지원하며 다른 기수 소속을 대상 행에 연결하지 못한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            insertMember(jdbc, f.generationId, f.staffId, "COMPLETED_MEMBER", null)
            insertMember(jdbc, f.generationId, f.staffId, "DEFERRED", null)
            val p = port.create(f.command())
            p.counts.totalCount shouldBe 6
            val onlyDeferred = port.create(f.command().copy(definition = f.command().definition.copy(invitationRoles = setOf(AfterpartyInvitationRole.DEFERRED))))
            onlyDeferred.counts.totalCount shouldBe 1
            val other = fixture(jdbc)
            val membership = jdbc.queryForObject("SELECT id FROM memberships WHERE user_id=?", Long::class.java,other.users[0])!!
            shouldThrow<DataAccessException> {
                jdbc.update("""INSERT INTO afterparty_recipients(afterparty_id,generation_id,membership_id,user_id,role_at_creation)
                    VALUES (?,?,?,?,'PLAYER')""",p.afterpartyId,f.generationId,membership,other.users[0])
            }
        }
        then("응답 시각 순으로 페이지를 나누고 미응답은 뒤에 ID순으로 반환한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc, playerCount = 22)
            val p = port.create(f.command())
            f.users.take(21).forEach { port.respond(p.afterpartyId, it, AfterpartyResponse.ATTENDING) }
            val one = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, null, 20)
            one.page.items.size shouldBe 20
            one.page.items.all { it.response == AfterpartyResponse.ATTENDING } shouldBe true
            val two = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, one.page.nextAnchor, 20)
            two.page.items.size shouldBe 4
            two.page.items.first().response shouldBe AfterpartyResponse.ATTENDING
            two.page.items.drop(1).all { it.respondedAt == null } shouldBe true
            (one.page.items + two.page.items).map { it.recipientId }.distinct().size shouldBe 24
            port.adminDetail(p.afterpartyId).counts.respondedCount shouldBe 21
            port.attendees(p.afterpartyId, f.users[0], null, 20).page.items.size shouldBe 20
            shouldThrow<AfterpartyResponseRequiredException> { port.attendees(p.afterpartyId, f.users.last(), null, 20) }
        }
        then("기수·사용자·투표 마감 필터와 같은 시각 ID 커서로 20건을 조회한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val ids = (1..21).map { port.create(f.command()).afterpartyId }
            val first = port.appList(f.users[0], AfterpartyAppFilter.OPEN, null, 20)
            first.items.map { it.summary.afterpartyId } shouldBe ids.reversed().take(20)
            port.appList(f.users[0], AfterpartyAppFilter.ALL, first.nextAnchor, 20).items.map { it.summary.afterpartyId } shouldBe listOf(ids.first())
            port.adminList(f.generationId, AfterpartyPeriod.UPCOMING, null, 20).items.map { it.afterpartyId } shouldBe ids.take(20)
            clock.time.set(BASE.plusSeconds(3600))
            port.appList(f.users[0], AfterpartyAppFilter.OPEN, null, 20).items shouldBe emptyList()
            port.appList(f.users[0], AfterpartyAppFilter.CLOSED, null, 20).items.first().summary.state shouldBe AfterpartyState.CLOSED
            port.adminList(f.generationId, AfterpartyPeriod.UPCOMING, null, 20).items shouldBe emptyList()
            val closed = port.adminList(f.generationId, AfterpartyPeriod.PAST, null, 20)
            closed.items.map { it.afterpartyId } shouldBe ids.reversed().take(20)
            closed.items.first().state shouldBe AfterpartyState.CLOSED
            port.adminList(f.generationId, AfterpartyPeriod.PAST, closed.nextAnchor, 20).items
                .map { it.afterpartyId } shouldBe listOf(ids.first())
            clock.time.set(BASE.plusSeconds(7200))
            port.adminList(f.generationId, AfterpartyPeriod.PAST, null, 20).items.first().state shouldBe AfterpartyState.ENDED
        }
    }
    given("사용자 투표와 운영진 수정") {
        then("앱은 마감부터 같은 값도 거절하고 Staff는 종료 후에도 정정·초기화하며 감사 이력을 남긴다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            val saved = port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.ATTENDING)
            clock.time.set(BASE.plusSeconds(10))
            port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.ATTENDING).respondedAt shouldBe saved.respondedAt
            val changed = port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.NOT_ATTENDING)
            changed.respondedAt shouldBe BASE.plusSeconds(10)
            port.attendees(p.afterpartyId, f.users[0], null, 20).totalCount shouldBe 0
            clock.time.set(BASE.plusSeconds(3600))
            shouldThrow<AfterpartyVotingClosedException> { port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.NOT_ATTENDING) }
            clock.time.set(BASE.plusSeconds(7200))
            val admin = port.adminRespond(p.afterpartyId, saved.recipientId, f.staffId, AfterpartyResponse.ATTENDING)
            admin.respondedAt shouldBe BASE.plusSeconds(7200)
            clock.time.set(BASE.plusSeconds(7300))
            port.adminRespond(p.afterpartyId, saved.recipientId, f.staffId, AfterpartyResponse.ATTENDING).respondedAt shouldBe admin.respondedAt
            port.adminRespond(p.afterpartyId, saved.recipientId, f.staffId, AfterpartyResponse.UNANSWERED).respondedAt shouldBe null
            jdbc.queryForObject("SELECT count(*) FROM afterparty_response_histories WHERE recipient_id=?", Int::class.java, saved.recipientId) shouldBe 2
            shouldThrow<AfterpartyResponseRequiredException> { port.attendees(p.afterpartyId, f.users[0], null, 20) }
        }
        then("운영진 감사 이력 저장이 실패하면 응답 수정도 함께 롤백한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            val recipient = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, null, 20).page.items.first()
            shouldThrow<AfterpartyUnavailableException> { port.adminRespond(p.afterpartyId, recipient.recipientId, Long.MAX_VALUE, AfterpartyResponse.ATTENDING) }
            port.appDetail(p.afterpartyId, recipient.userId).response shouldBe AfterpartyResponse.UNANSWERED
        }
        then("대상자 잠금 대기 중 마감되면 잠금 획득 후 시간을 재검사한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            val pool = Executors.newFixedThreadPool(2)
            val locked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val waiting = CountDownLatch(1)
            val lockerPid = AtomicInteger()
            val waiterPid = AtomicInteger()
            try {
                val holder = pool.submit {
                    TransactionTemplate(transactionManager).execute {
                        lockerPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!)
                        jdbc.update("UPDATE users SET updated_at=updated_at WHERE id=?", f.users[0])
                        locked.countDown(); check(release.await(15, TimeUnit.SECONDS))
                    }
                }
                check(locked.await(10, TimeUnit.SECONDS))
                val voter = pool.submit<Throwable?> {
                    try {
                        TransactionTemplate(transactionManager).execute {
                            waiterPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!)
                            waiting.countDown()
                            port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.ATTENDING)
                        }; null
                    } catch (e: Throwable) { e }
                }
                check(waiting.await(10, TimeUnit.SECONDS))
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                var blocked = false
                while (System.nanoTime() < until) {
                    blocked = jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))", Boolean::class.java, lockerPid.get(), waiterPid.get())!!
                    if (blocked) break
                    Thread.sleep(10)
                }
                blocked shouldBe true
                clock.time.set(BASE.plusSeconds(3600)); release.countDown()
                holder.get(10, TimeUnit.SECONDS)
                (voter.get(10, TimeUnit.SECONDS) is AfterpartyVotingClosedException) shouldBe true
                port.appDetail(p.afterpartyId, f.users[0]).response shouldBe AfterpartyResponse.UNANSWERED
            } finally { release.countDown(); pool.shutdownNow() }
        }
        then("탈퇴 잠금을 기다리던 사용자 수정은 탈퇴 커밋 후 다시 검사하여 거절한다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            val result = lockedRace(jdbc, transactionManager, f.users[0], {
                jdbc.update("UPDATE memberships SET status='WITHDRAWN',withdrawn_at=now(),status_changed_at=now() WHERE user_id=?", f.users[0])
                jdbc.update("UPDATE users SET name=NULL,phone_number=NULL,oidc_subject=NULL,deleted_at=now() WHERE id=?", f.users[0])
            }) { port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.ATTENDING) }
            (result.exceptionOrNull() is AfterpartyNotFoundException) shouldBe true
            port.adminDetail(p.afterpartyId).counts.totalCount shouldBe 3
            jdbc.queryForObject("SELECT response FROM afterparty_recipients WHERE afterparty_id=? AND user_id=?", String::class.java, p.afterpartyId, f.users[0]) shouldBe "UNANSWERED"
        }
        then("사용자 투표가 커밋되기를 기다린 운영진 정정은 최신 응답을 감사 이력에 남긴다") {
            clock.time.set(BASE)
            val f = fixture(jdbc)
            val p = port.create(f.command())
            val recipient = port.recipients(p.afterpartyId, AfterpartyResponseFilter.ALL, null, 20).page.items.first { it.userId == f.users[0] }
            val result = lockedRace(jdbc, transactionManager, f.users[0], {
                port.respond(p.afterpartyId, f.users[0], AfterpartyResponse.ATTENDING)
            }) { port.adminRespond(p.afterpartyId, recipient.recipientId, f.staffId, AfterpartyResponse.NOT_ATTENDING) }
            result.getOrThrow().response shouldBe AfterpartyResponse.NOT_ATTENDING
            port.appDetail(p.afterpartyId, f.users[0]).response shouldBe AfterpartyResponse.NOT_ATTENDING
            jdbc.queryForObject("SELECT previous_response FROM afterparty_response_histories WHERE recipient_id=?",String::class.java,recipient.recipientId) shouldBe "ATTENDING"
        }
    }
})

private val BASE = Instant.parse("2035-01-01T00:00:00Z")
private val SEQUENCE = AtomicInteger(70000)
class AfterpartyTestClock : Clock() {
    val time = AtomicReference(BASE)
    override fun instant(): Instant = time.get()
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAfterpartyAdapter::class)
internal class AfterpartyTestApplication {
    @Bean @ServiceConnection fun postgres() = PostgreSQLContainer("postgres:17-alpine")
    @Bean fun clock() = AfterpartyTestClock()
}
private data class Fixture(val generationId: Long, val staffId: Long, val teamId: Long, val users: List<Long>) {
    fun command() = CreateAfterpartyCommand(generationId, staffId, AfterpartyDefinition("뒤풀이", "함께 해요", BASE.plusSeconds(7200), BASE.plusSeconds(3600), AfterpartyInvitationRole.entries.toSet()))
}
private fun fixture(jdbc: JdbcTemplate, playerCount: Int = 2): Fixture {
    val n = SEQUENCE.incrementAndGet()
    val date = LocalDate.of(2300, 1, 1).plusDays((n - 70000L) * 2)
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'뒤풀이 기수',?,?) RETURNING id", Long::class.java, n, date, date.plusDays(1))!!
    val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, "afterparty-$n")!!
    val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'원래 팀') RETURNING id", Long::class.java, generation)!!
    val users = (1..playerCount).map { insertMember(jdbc, generation, staff, "PLAYER", team) } +
        insertMember(jdbc, generation, staff, "STAFF", team) + insertMember(jdbc, generation, staff, "OB", null)
    return Fixture(generation, staff, team, users)
}
private fun insertMember(jdbc: JdbcTemplate, generation: Long, staff: Long, role: String, team: Long?): Long {
    val n = SEQUENCE.incrementAndGet()
    val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id", Long::class.java, "팀원$n", "+8210$n", "afterparty-$n")!!
    val entryRole = role.takeIf { it in setOf("PLAYER", "OB", "STAFF") } ?: "PLAYER"
    val member = jdbc.queryForObject("""INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at)
        VALUES (?,'APPROVED','STAFF',?,?,now()) RETURNING id""", Long::class.java, user, entryRole, staff)!!
    jdbc.update("""INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at,team_id)
        VALUES (?,?,?,?,?,'SERVER',now(),now(),?)""", user, member, generation, entryRole, role, team)
    return user
}

/** Synchronize on the actual PostgreSQL lock graph, not a cached pg_stat_activity snapshot. */
private fun <T> lockedRace(jdbc: JdbcTemplate, manager: PlatformTransactionManager, userId: Long,
    holderChange: () -> Unit, waiterAction: () -> T): Result<T> {
    val pool = Executors.newFixedThreadPool(2)
    val locked = CountDownLatch(1)
    val release = CountDownLatch(1)
    val waiting = CountDownLatch(1)
    val lockerPid = AtomicInteger()
    val waiterPid = AtomicInteger()
    try {
        val holder = pool.submit {
            TransactionTemplate(manager).execute {
                lockerPid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!)
                jdbc.update("UPDATE users SET updated_at=updated_at WHERE id=?",userId)
                holderChange()
                locked.countDown(); check(release.await(15,TimeUnit.SECONDS))
            }
        }
        check(locked.await(10,TimeUnit.SECONDS))
        val waiter = pool.submit<Result<T>> {
            runCatching {
                requireNotNull(TransactionTemplate(manager).execute {
                    waiterPid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!)
                    waiting.countDown(); waiterAction()
                })
            }
        }
        check(waiting.await(10,TimeUnit.SECONDS))
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var blocked = false
        while (System.nanoTime() < until) {
            blocked = jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))",Boolean::class.java,lockerPid.get(),waiterPid.get())!!
            if (blocked) break
            Thread.sleep(10)
        }
        check(blocked) { "Expected database row-lock contention was not observed." }
        release.countDown()
        holder.get(10,TimeUnit.SECONDS)
        return waiter.get(10,TimeUnit.SECONDS)
    } finally { release.countDown(); pool.shutdownNow() }
}
