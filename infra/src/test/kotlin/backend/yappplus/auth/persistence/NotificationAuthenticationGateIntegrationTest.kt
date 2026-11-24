package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.*
import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.*
import backend.yappplus.notification.persistence.*
import backend.yappplus.user.OidcProvider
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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes=[AuthPersistenceAdapterIntegrationTest.TestApplication::class],properties=["spring.config.import=classpath:application-db.yml"])
@ApplyExtension(SpringExtension::class)
internal class NotificationAuthenticationGateIntegrationTest @Autowired constructor(
    users:UserPort,sessions:SessionPort,auth:AuthenticationDecisionPort,access:AccessTokenAuthenticationPort,jdbc:JdbcTemplate,manager:PlatformTransactionManager,
):BehaviorSpec({
    given("로그인과기기등록의공통잠금순서"){
        then("기기등록이User행을기다리는동안로그인은User를잡지않고gate에서대기한다"){
            val now=Instant.parse("2035-01-01T00:00:00Z");val identity=OidcIdentity(OidcProvider.GOOGLE,"gate-${UUID.randomUUID()}",null)
            val user=users.create("기기경합회원","+821099999999",identity);val session=sessions.issue(user.id,now)
            val sessionId=access.authenticateSession(session.accessToken,now)!!.sessionId
            val crypto=object:NotificationTokenProtector{
                override fun encrypt(value:String):ByteArray{TransactionSynchronizationManager.isActualTransactionActive() shouldBe false;return value.toByteArray()}
                override fun decrypt(value:ByteArray)=String(value)
                override fun digest(value:String):DigestPair{TransactionSynchronizationManager.isActualTransactionActive() shouldBe false;return DigestPair(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)},null)}
            }
            val adapter=NotificationPersistenceAdapter(jdbc,crypto,NotificationSendSafetyPort{NotificationSafetyDecision.ALLOWED},manager)
            val held=CountDownLatch(1);val release=CountDownLatch(1);val holderPid=AtomicInteger();val pool=Executors.newFixedThreadPool(3)
            try{
                // Deliberately ungated administrative fixture blocks the actual device adapter at User.
                val holder=pool.submit{TransactionTemplate(manager).executeWithoutResult{holderPid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Int::class.java)!!);jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",user.id);held.countDown();check(release.await(10,TimeUnit.SECONDS))}}
                check(held.await(10,TimeUnit.SECONDS))
                val registration=pool.submit{adapter.registerDevice(DeviceRegistrationCommand(user.id,sessionId,"installation-${UUID.randomUUID()}",DevicePlatform.IOS,"token-${UUID.randomUUID()}"),now)}
                awaitLock(jdbc,"SELECT count(*) FROM pg_locks WHERE NOT granted AND ${holderPid.get()}=ANY(pg_blocking_pids(pid))")
                val login=pool.submit<AuthenticationResult>{auth.authenticate(identity,now,600)}
                awaitLock(jdbc,"SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND classid=17380 AND objid=147 AND objsubid=2 AND mode='ShareLock' AND NOT granted")
                release.countDown();holder.get(10,TimeUnit.SECONDS);registration.get(10,TimeUnit.SECONDS)
                (login.get(10,TimeUnit.SECONDS) is AuthenticationResult.SignedIn) shouldBe true
                jdbc.queryForObject("SELECT count(*) FROM notification_device_registrations WHERE user_id=?",Int::class.java,user.id) shouldBe 1
            }finally{release.countDown();pool.shutdownNow()}
        }
        then("actor트랜잭션에서worker로잠금승격하는잘못된호출은대기하지않고거절한다"){
            TransactionTemplate(manager).executeWithoutResult{
                NotificationMutationGate.actor(jdbc)
                io.kotest.assertions.throwables.shouldThrow<IllegalStateException>{NotificationMutationGate.worker(jdbc)}
            }
        }
    }
})
private fun awaitLock(jdbc:JdbcTemplate,query:String){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(jdbc.queryForObject(query,Int::class.java)==0){check(System.nanoTime()<end);Thread.sleep(10)}}
