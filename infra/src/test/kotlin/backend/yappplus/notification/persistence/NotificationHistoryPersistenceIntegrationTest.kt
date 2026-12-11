package backend.yappplus.notification.persistence

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.notification.application.NotificationHistoryCursor
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import backend.yappplus.afterparty.application.*
import backend.yappplus.afterparty.persistence.*
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.time.Instant

internal class NotificationHistoryPersistenceIntegrationTest : BehaviorSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    lateinit var jdbc: JdbcTemplate
    lateinit var adapter: NotificationHistoryPersistenceAdapter
    val base = Instant.parse("2026-11-02T00:00:00Z")
    var sequence = 0

    beforeSpec {
        postgres.start()
        Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration").load().migrate()
        jdbc = JdbcTemplate(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        adapter = NotificationHistoryPersistenceAdapter(jdbc)
    }
    afterSpec { postgres.stop() }

    fun createStaff(): Long {
        sequence++
        return jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",
            Long::class.java, "history-$sequence")!!
    }

    fun createJob(staffId: Long, status: String, createdAt: Instant = base, scheduledAt: Instant? = null,
                  finalizedAt: Instant? = null, position: String? = null): Long {
        sequence++
        return jdbc.queryForObject("""INSERT INTO notification_jobs
            (staff_id,idempotency_key,request_fingerprint,content,target_role,target_position,status,scheduled_at,created_at,finalized_at)
            VALUES (?,?,?,'테스트 알림','ALL_USERS',?,?,?,?,?) RETURNING id""".trimIndent(), Long::class.java,
            staffId, "history-key-$sequence", "a".repeat(64), position, status,
            scheduledAt?.let(Timestamp::from), Timestamp.from(createdAt), finalizedAt?.let(Timestamp::from))!!
    }

    fun addResult(jobId: Long, at: Instant?, result: String?): Long {
        sequence++
        val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
            VALUES ('이력 회원',?, 'APPLE',?) RETURNING id""".trimIndent(), Long::class.java,
            "+8210999${sequence.toString().padStart(4, '0')}", "history-user-$sequence")!!
        val recipient = jdbc.queryForObject("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) RETURNING id",
            Long::class.java, jobId, user, Timestamp.from(base))!!
        val delivery = jdbc.queryForObject("""INSERT INTO notification_deliveries(job_id,recipient_id,status,created_at)
            VALUES (?,?,'FAILED',?) RETURNING id""".trimIndent(), Long::class.java, jobId, recipient, Timestamp.from(base))!!
        jdbc.update("""INSERT INTO notification_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at,result_at,result)
            VALUES (?,1,gen_random_uuid(),?,?,?)""".trimIndent(), delivery, Timestamp.from(base), at?.let(Timestamp::from), result)
        return delivery
    }

    fun cleanup(staffId: Long) {
        jdbc.update("""DELETE FROM notification_delivery_attempts WHERE delivery_id IN
            (SELECT d.id FROM notification_deliveries d JOIN notification_jobs j ON j.id=d.job_id WHERE j.staff_id=?)""".trimIndent(), staffId)
        jdbc.update("DELETE FROM notification_deliveries WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staffId)
        jdbc.update("DELETE FROM notification_recipients WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staffId)
        jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staffId)
        jdbc.update("DELETE FROM staff WHERE id=?", staffId)
        jdbc.update("DELETE FROM users WHERE oidc_subject LIKE 'history-user-%'")
    }

    given("예약·발송 중·최종 결과가 섞인 알림 작업") {
        then("각 상태의 기준 시각을 계산해 미래 예약과 동률 ID를 최신순으로 정렬한다") {
            val staff = createStaff()
            try {
                val scheduled = createJob(staff, "SCHEDULED", scheduledAt = base.plusSeconds(3600))
                val queued = createJob(staff, "QUEUED", createdAt = base.plusSeconds(600))
                val sending = createJob(staff, "SENDING")
                addResult(sending, base.plusSeconds(1200), "RETRYABLE_FAILURE")
                val retry = createJob(staff, "RETRY_PENDING", scheduledAt = base.plusSeconds(900))
                val completed = createJob(staff, "COMPLETED", finalizedAt = base.plusSeconds(2000), position = "PM")
                addResult(completed, base.plusSeconds(1500), "ACCEPTED")
                val partial = createJob(staff, "PARTIALLY_FAILED", finalizedAt = base.plusSeconds(1900))
                addResult(partial, base.plusSeconds(1400), "ACCEPTED")
                addResult(partial, base.plusSeconds(1600), "DEV_SEND_SAFETY_BLOCKED")
                val failed = createJob(staff, "FAILED", finalizedAt = base.plusSeconds(700))
                val noRecipients = createJob(staff, "NO_RECIPIENTS", finalizedAt = base.plusSeconds(500))
                val noDevices = createJob(staff, "NO_DEVICES", finalizedAt = base.plusSeconds(400))
                val canceled = createJob(staff, "CANCELED", scheduledAt = base.plusSeconds(7200), finalizedAt = base.plusSeconds(300))
                val rows = adapter.findPage(null, 21)
                rows.map { it.id } shouldBe listOf(scheduled, partial, completed, sending, retry, failed, queued, noRecipients, noDevices, canceled)
                rows.first { it.id == partial }.referenceAt shouldBe base.plusSeconds(1600)
                rows.first { it.id == failed }.referenceAt shouldBe base.plusSeconds(700)
                rows.first { it.id == completed }.targetPosition?.name shouldBe "PM"
            } finally { cleanup(staff) }
        }
    }

    given("처리결과가없거나NULL인경우와한작업의여러처리결과") {
        then("상태별fallback과최신결과를보존하며예약시각을우선한다") {
            val staff=createStaff()
            try {
                val queued=createJob(staff,"QUEUED")
                val scheduledQueued=createJob(staff,"QUEUED",scheduledAt=base.plusSeconds(900))
                addResult(scheduledQueued,null,null)
                val sending=createJob(staff,"SENDING",createdAt=base.plusSeconds(600))
                addResult(sending,null,null)
                val failed=createJob(staff,"FAILED",finalizedAt=base.plusSeconds(700))
                addResult(failed,null,null)
                val failedWithResult=createJob(staff,"FAILED",finalizedAt=base.plusSeconds(400))
                addResult(failedWithResult,base.plusSeconds(1200),"PERMANENT_FAILURE")
                val scheduled=createJob(staff,"SCHEDULED",scheduledAt=base.plusSeconds(3600))
                addResult(scheduled,base.plusSeconds(5000),"ACCEPTED")
                val completed=createJob(staff,"COMPLETED",finalizedAt=base.plusSeconds(6000))
                val delivery=addResult(completed,base.plusSeconds(1100),"RETRYABLE_FAILURE")
                jdbc.update("""INSERT INTO notification_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at,result_at,result)
                    VALUES (?,2,gen_random_uuid(),?,?,'ACCEPTED')""",delivery,Timestamp.from(base),Timestamp.from(base.plusSeconds(1300)))
                addResult(completed,base.plusSeconds(1250),"ACCEPTED")
                val rows=adapter.findPage(null,21)
                rows.map{it.id} shouldBe listOf(scheduled,completed,failedWithResult,scheduledQueued,failed,sending,queued)
                val times=rows.associate{it.id to it.referenceAt}
                times shouldBe mapOf(scheduled to base.plusSeconds(3600),completed to base.plusSeconds(1300),failedWithResult to base.plusSeconds(1200),
                    scheduledQueued to base.plusSeconds(900),failed to base.plusSeconds(700),sending to base.plusSeconds(600),queued to base)
            } finally { cleanup(staff) }
        }
        then("유효한세션·정산알림과그처리결과는운영진일반알림이력에섞이지않는다") {
            val manager=DataSourceTransactionManager(requireNotNull(jdbc.dataSource))
            TransactionTemplate(manager).executeWithoutResult { tx ->
                try {
                    val staff=createStaff();val general=createJob(staff,"QUEUED")
                    val clock=SettlementTestClock();val parties=PostgresAfterpartyAdapter(jdbc,manager,clock)
                    val f=settlementFixture(jdbc,parties,clock,2)
                    val settlements=PostgresSettlementAdapter(jdbc,manager,clock,SettlementNotificationPlanner(jdbc,manager))
                    val settlement=settlements.create(SettlementCreateCommand(f.afterpartyId,f.users[0],f.input(setOf(f.recipients[1])),byteArrayOf(1),emptyList()))
                    val settlementJob=jdbc.queryForObject("SELECT id FROM notification_jobs WHERE settlement_id=?",Long::class.java,settlement.settlementId)!!
                    addResult(settlementJob,base.plusSeconds(9000),"ACCEPTED")
                    val session=jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name)
                        VALUES (?,'이력 소스 검증','REGULAR',?,?,'장소') RETURNING id""",Long::class.java,f.generationId,Timestamp.from(base),Timestamp.from(base.plusSeconds(7200)))!!
                    val reminder=jdbc.queryForObject("""INSERT INTO notification_jobs(idempotency_key,request_fingerprint,content,target_role,status,source,session_id,reminder_kind,
                        scheduled_at,valid_until,session_starts_at,session_ends_at,created_at)
                        VALUES ('history-reminder',repeat('d',64),'세션 안내','PLAYER','SCHEDULED','SESSION_REMINDER',?,'AFTER_REGULAR_START',?,?,?,?,?) RETURNING id""",
                        Long::class.java,session,Timestamp.from(base.plusSeconds(600)),Timestamp.from(base.plusSeconds(7200)),Timestamp.from(base),Timestamp.from(base.plusSeconds(7200)),Timestamp.from(base))!!
                    addResult(reminder,base.plusSeconds(10000),"ACCEPTED")
                    adapter.findPage(null,21).map{it.id} shouldBe listOf(general)
                } finally { tx.setRollbackOnly() }
            }
        }
    }

    given("기준 시각이 같은 알림 21건") {
        then("ID 역순으로 20건을 반환하고 마지막 행 키에서 다음 페이지를 시작한다") {
            val staff = createStaff()
            try {
                val jobs = (1..21).map { createJob(staff, "QUEUED") }
                val first = adapter.findPage(null, 21)
                first.map { it.id } shouldBe jobs.reversed()
                val lastReturned = first[19]
                adapter.findPage(NotificationHistoryCursor(lastReturned.referenceAt, lastReturned.id), 21)
                    .map { it.id } shouldBe listOf(jobs.first())
                jdbc.update("UPDATE notification_jobs SET status='SCHEDULED',scheduled_at=? WHERE id=?",
                    Timestamp.from(base.plusSeconds(3600)), jobs.first())
                adapter.findPage(null, 1).single().id shouldBe jobs.first()
            } finally { cleanup(staff) }
        }
    }

    given("작업 10000건과 처리 결과 10000건") {
        then("첫 페이지와 다음 페이지의 실행 계획을 기록하고 진단 임계값을 확인한다") {
            val staff = createStaff()
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('이력 성능 회원','+821099998899','APPLE','history-user-benchmark') RETURNING id""".trimIndent(), Long::class.java)!!
            try {
                jdbc.update("""INSERT INTO notification_jobs
                    (staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at,finalized_at)
                    SELECT ?, 'benchmark-' || n, repeat('c',64),'성능 알림','ALL_USERS','COMPLETED',?,?
                    FROM generate_series(1,10000) AS n""".trimIndent(), staff, Timestamp.from(base), Timestamp.from(base.plusSeconds(2)))
                jdbc.update("""INSERT INTO notification_recipients(job_id,user_id,created_at)
                    SELECT id,?,? FROM notification_jobs WHERE staff_id=?""".trimIndent(), user, Timestamp.from(base), staff)
                jdbc.update("""INSERT INTO notification_deliveries(job_id,recipient_id,status,created_at)
                    SELECT r.job_id,r.id,'ACCEPTED',? FROM notification_recipients r
                    JOIN notification_jobs j ON j.id=r.job_id WHERE j.staff_id=?""".trimIndent(), Timestamp.from(base), staff)
                jdbc.update("""INSERT INTO notification_delivery_attempts
                    (delivery_id,attempt_number,lease_owner,claimed_at,result_at,result)
                    SELECT d.id,1,gen_random_uuid(),?,?,'ACCEPTED' FROM notification_deliveries d
                    JOIN notification_jobs j ON j.id=d.job_id WHERE j.staff_id=?""".trimIndent(),
                    Timestamp.from(base), Timestamp.from(base.plusSeconds(1)), staff)
                listOf("notification_jobs", "notification_recipients", "notification_deliveries", "notification_delivery_attempts")
                    .forEach { jdbc.execute("ANALYZE $it") }
                val firstPlan = jdbc.query("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) ${notificationHistoryPageSql(false)}",
                    { rs, _ -> rs.getString(1) }, 21)
                val first = adapter.findPage(null, 21)
                val anchor = first[19]
                val nextPlan = jdbc.query("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) ${notificationHistoryPageSql(true)}",
                    { rs, _ -> rs.getString(1) }, Timestamp.from(anchor.referenceAt), anchor.id, 21)
                val firstMs = executionTimeMs(firstPlan)
                val nextMs = executionTimeMs(nextPlan)
                println("notification-history EXPLAIN ANALYZE jobs=10000 attempts=10000 firstMs=$firstMs nextMs=$nextMs")
                println(firstPlan.joinToString("\n"))
                println(nextPlan.joinToString("\n"))
                listOf(firstPlan,nextPlan).forEach { plan ->
                    // Detect per-job aggregation without forbidding legitimate nested index lookups.
                    check(planNodes(parsePlan(plan).path("Plan")).filter { it.path("Node Type").asText()=="Aggregate" }
                        .none { it.path("Actual Loops").asDouble()>=10000 }) { "작업별 반복 집계가 재발했습니다." }
                }
                check(firstMs <= 2000 && nextMs <= 2000) { "이력 조회 실행 계획을 재검토해야 합니다: first=$firstMs ms next=$nextMs ms" }
            } finally { cleanup(staff) }
        }
    }
})

private fun parsePlan(plan:List<String>):JsonNode=JsonMapper.builder().build().readTree(plan.joinToString("\n"))[0]
private fun executionTimeMs(plan:List<String>):Double {
    val value=parsePlan(plan).path("Execution Time")
    check(value.isNumber) { "EXPLAIN ANALYZE 실행 시간을 찾지 못했습니다." }
    return value.asDouble()
}
private fun planNodes(node:JsonNode):Sequence<JsonNode> = sequence {
    yield(node)
    node.path("Plans").forEach { yieldAll(planNodes(it)) }
}
