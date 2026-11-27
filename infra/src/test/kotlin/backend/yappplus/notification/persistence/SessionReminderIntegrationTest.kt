package backend.yappplus.notification.persistence

import backend.yappplus.notification.application.*
import backend.yappplus.notification.crypto.DigestPair
import backend.yappplus.notification.crypto.NotificationTokenProtector
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal class SessionReminderIntegrationTest : BehaviorSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    lateinit var jdbc: JdbcTemplate
    lateinit var adapter: NotificationPersistenceAdapter
    val clock = ReminderClock(Instant.parse("2026-11-20T08:59:00Z"))
    val sent = java.util.Collections.synchronizedList(mutableListOf<PushMessage>())
    val sender = PushSenderPort { sent += it; PushResult.ACCEPTED }
    val protector = object : NotificationTokenProtector {
        override fun encrypt(value: String) = value.toByteArray()
        override fun decrypt(value: ByteArray) = String(value)
        override fun digest(value: String) = DigestPair(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }, null)
    }
    beforeSpec {
        postgres.start()
        Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).locations("classpath:db/migration").load().migrate()
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        jdbc = JdbcTemplate(source)
        adapter = NotificationPersistenceAdapter(jdbc, protector, NotificationSendSafetyPort { NotificationSafetyDecision.ALLOWED }, DataSourceTransactionManager(source), clock)
    }
    afterSpec { postgres.stop() }
    beforeTest {
        jdbc.execute("TRUNCATE TABLE generations, users, staff, notification_jobs, session_reminder_dispatch_state RESTART IDENTITY CASCADE")
        sent.clear()
        clock.at.set(Instant.parse("2026-11-20T08:59:00Z"))
    }
    fun fixture(): ReminderFixture {
        val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (777,'알림 검증 기수','2026-01-01','2026-12-31') RETURNING id", Long::class.java)!!
        val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'정기 검증','REGULAR','2026-11-21T05:00:00Z','2026-11-21T09:00:00Z','장소') RETURNING id", Long::class.java, generation)!!
        val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('reminder-test',crypt('test-only',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증 회원','+821099991234','GOOGLE','reminder-test-user') RETURNING id", Long::class.java)!!
        val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,now()) RETURNING id", Long::class.java, user, staff)!!
        val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER','SERVER',now(),now()) RETURNING id", Long::class.java, user, member, generation)!!
        return ReminderFixture(generation, session, staff, user, member, membership)
    }
    fun dispatch(at: Instant) { clock.at.set(at); adapter.dispatchDue(at, 100, sender) }

    fun device(f: ReminderFixture, userId: Long = f.user) {
        val session = UUID.randomUUID()
        jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
            session, userId, "a".repeat(64), "b".repeat(64), Timestamp.from(clock.instant().plusSeconds(604800)), Timestamp.from(clock.instant().plusSeconds(1209600)))
        adapter.registerDevice(DeviceRegistrationCommand(userId, session, "installation-$userId", DevicePlatform.ANDROID, "token-$userId"), clock.instant())
    }
    fun player(f: ReminderFixture, index: Int, status: String = "PLAYER", team: Long? = null): Pair<Long, Long> {
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id", Long::class.java,
            "추가 검증$index", "+82109999${index.toString().padStart(4, '0')}", "reminder-extra-$index")!!
        val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at) VALUES (?,'APPROVED','STAFF','PLAYER',?,now()) RETURNING id", Long::class.java, user, f.staff)!!
        val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,team_id,joined_at,status_changed_at,withdrawn_at) VALUES (?,?,?,'PLAYER',?,'PM',?,now(),now(),?) RETURNING id", Long::class.java,
            user, member, f.generation, status, team, if (status == "WITHDRAWN") Timestamp.from(clock.instant()) else null)!!
        return user to membership
    }
    fun absent(f: ReminderFixture, membership: Long = f.membership) {
        jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,submitted_at) VALUES (?,?,?,'ABSENT',?)",
            f.generation, f.session, membership, Timestamp.from(Instant.parse("2026-11-21T04:59:00Z")))
    }
    fun team(f: ReminderFixture, name: String) = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,?) RETURNING id", Long::class.java, f.generation, name)!!
    fun photo(f: ReminderFixture, team: Long, status: String, members: List<Pair<Long, Boolean>>) {
        val key = "test-photo-${UUID.randomUUID()}"
        val upload = jdbc.queryForObject("""INSERT INTO team_attendance_photo_uploads(generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at)
            VALUES (?,?,?,?,?,'image/png',1,?,?) RETURNING id""", Long::class.java, f.generation, f.session, team, f.membership, key, "a".repeat(64), Timestamp.from(clock.instant().plusSeconds(600)))!!
        val id = jdbc.queryForObject("""INSERT INTO team_attendance_photos(upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at,status)
            VALUES (?,?,?,?,?,?,'version','image/png',1,?,?,?,?) RETURNING id""", Long::class.java, upload, f.generation, f.session, team, f.membership, key, "a".repeat(64), Timestamp.from(clock.instant()), Timestamp.from(clock.instant()), status)!!
        members.forEach { (membership, selected) -> jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?,'팀원',?)", id, membership, selected) }
    }

    given("신규 payload와 과거 NULL 예약의 호환 경계") {
        then("새 시작후 알림은 기존 목록 본문과 HOME 푸시 스냅샷을 분리한다") {
            val f = fixture(); device(f)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-21T05:10:00Z"))
            val message = sent.single { it.reminderKind?.name == "AFTER_REGULAR_START" }
            message.content shouldBe "오늘 세션 출석이 아직 확인되지 않았어요."
            message.payload?.navigationTarget shouldBe NotificationNavigationTarget.HOME
            message.payload?.body shouldBe "정기 검증 · 출석을 인증해 주세요."
            val row = UserNotificationListAdapter(jdbc).find(f.user, null, 20).first { it.reminderKind?.name == "AFTER_REGULAR_START" }
            row.content shouldBe message.content
            row.navigationTarget shouldBe NotificationNavigationTarget.HOME
        }
        then("NULL 예약은 반복 조회와 상태 정리만으로 변환하지 않고 실제 일정 변경 때만 새 스냅샷을 기록한다") {
            val f = fixture()
            dispatch(clock.instant())
            jdbc.update("UPDATE notification_jobs SET push_title=NULL,push_body=NULL,navigation_target=NULL WHERE source='SESSION_REMINDER'")
            val count = jdbc.queryForObject("SELECT count(*) FROM notification_jobs", Int::class.java)
            dispatch(clock.instant())
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE push_title IS NOT NULL", Int::class.java) shouldBe 0
            jdbc.update("UPDATE sessions SET starts_at=starts_at+INTERVAL '1 minute',ends_at=ends_at+INTERVAL '1 minute' WHERE id=?", f.session)
            dispatch(clock.instant())
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs", Int::class.java) shouldBe count
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE push_title IS NOT NULL", Int::class.java) shouldBe count
        }
    }

    given("정기 세션과 해당 기수 승인 PLAYER") {
        then("전날 한국 시각 18시에 기기가 없어도 알림 목록을 한 번 생성한다") {
            val f = fixture()
            dispatch(clock.instant())
            dispatch(Instant.parse("2026-11-20T09:00:00Z"))
            dispatch(Instant.parse("2026-11-20T09:00:30Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
            val rows = UserNotificationListAdapter(jdbc).find(f.user, null, 20)
            rows.single().content shouldBe "내일 세션이 있어요.\n내일 14:00, 정기 세션이 열려요. 늦지 않게 와 주세요."
        }
        then("전날 안내는 결석 보고와 운영진 처리 여부에 관계없이 PLAYER 전체에게 발송한다") {
            val f = fixture(); absent(f); device(f)
            jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,staff_override_status) VALUES (?,?,?,'ABSENT','ABSENT')", f.generation, f.session, f.membership)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-20T09:00:00Z"))
            sent.single().sessionId shouldBe f.session
            sent.single().reminderKind?.name shouldBe "DAY_BEFORE_REGULAR"
        }
        then("시작 후 알림은 늦은 결석 보고 체크인 운영진 최종 정정과 다른 역할을 제외한다") {
            val f = fixture(); absent(f)
            val checked = player(f, 2)
            val manual = player(f, 3)
            val undecided = player(f, 4)
            listOf("OB", "COMPLETED_MEMBER", "DEFERRED", "WITHDRAWN").forEachIndexed { i, status -> player(f, i + 10, status) }
            val deleted = player(f, 20)
            jdbc.update("UPDATE users SET deleted_at=? WHERE id=?", Timestamp.from(clock.instant()), deleted.first)
            jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method) VALUES (?,?,?,'PRESENT',?,'CODE')", f.generation, f.session, checked.second, Timestamp.from(Instant.parse("2026-11-21T05:00:00Z")))
            jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,staff_override_status) VALUES (?,?,?,'ABSENT','ABSENT')", f.generation, f.session, manual.second)
            jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,staff_override_status) VALUES (?,?,?,'UNDECIDED','UNDECIDED')", f.generation, f.session, undecided.second)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-21T05:10:00Z"))
            jdbc.queryForList("SELECT r.user_id FROM notification_recipients r JOIN notification_jobs j ON j.id=r.job_id WHERE j.reminder_kind='AFTER_REGULAR_START'", Long::class.java) shouldBe listOf(undecided.first)
        }
        then("TEAM 대기 사진 선택자는 팀 이동 후에도 제외하고 승인 팀 신규 합류자와 미배정도 제외한다") {
            val f = fixture()
            jdbc.update("UPDATE sessions SET session_type='TEAM',location_name=NULL WHERE id=?", f.session)
            val oldTeam = team(f, "기존 팀"); val movedTeam = team(f, "이동 팀"); val approvedTeam = team(f, "승인 팀")
            jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", oldTeam, f.membership)
            val pendingUnselected = player(f, 2, team = oldTeam)
            val approvedUnselected = player(f, 3, team = approvedTeam)
            val newJoiner = player(f, 4, team = approvedTeam)
            player(f, 5)
            photo(f, oldTeam, "PENDING", listOf(f.membership to true, pendingUnselected.second to false))
            photo(f, approvedTeam, "APPROVED", listOf(approvedUnselected.second to false))
            jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", movedTeam, f.membership)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-21T08:50:00Z"))
            jdbc.queryForList("SELECT user_id FROM notification_recipients", Long::class.java) shouldBe listOf(pendingUnselected.first)
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR' OR reminder_kind='AFTER_REGULAR_START'", Int::class.java) shouldBe 0
        }
        then("첫 활성화 이전 알림은 소급하지 않고 장애 후 유효 기간 안의 알림만 복구한다") {
            val f = fixture()
            dispatch(Instant.parse("2026-11-20T09:00:30Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", Int::class.java) shouldBe 0
            dispatch(Instant.parse("2026-11-21T05:12:00Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
            dispatch(Instant.parse("2026-11-21T09:00:00Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
        }
        then("전날 자정부터는 지연된 전날 안내를 발송하지 않는다") {
            val f = fixture(); dispatch(clock.instant())
            dispatch(Instant.parse("2026-11-20T15:00:00Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 0
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", String::class.java) shouldBe "CANCELED"
        }
        then("미발송 시간 수정은 본문과 일정 스냅샷에 반영하고 관리자 목록과 취소에는 노출하지 않는다") {
            val f = fixture(); dispatch(clock.instant())
            jdbc.update("UPDATE sessions SET starts_at='2026-11-21T06:00:00Z',ends_at='2026-11-21T10:00:00Z' WHERE id=?", f.session)
            dispatch(Instant.parse("2026-11-20T09:00:00Z"))
            val row = UserNotificationListAdapter(jdbc).find(f.user, null, 20).single()
            row.content.contains("15:00") shouldBe true
            row.sessionId shouldBe f.session
            row.reminderKind?.name shouldBe "DAY_BEFORE_REGULAR"
            row.type shouldBe UserNotificationType.SESSION_REMINDER
            val id = jdbc.queryForObject("SELECT id FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", Long::class.java)!!
            adapter.cancel(id, clock.instant()) shouldBe CancelResult.NOT_FOUND
            NotificationHistoryPersistenceAdapter(jdbc).findPage(null, 20) shouldBe emptyList()
        }
        then("마감 삭제 유형 변경의 미발송 일정은 취소하고 미래 일정일 때만 되살린다") {
            val f = fixture(); dispatch(clock.instant())
            jdbc.update("UPDATE sessions SET attendance_closed_at=? WHERE id=?", Timestamp.from(clock.instant()), f.session)
            dispatch(clock.instant().plusSeconds(1))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE status='CANCELED'", Int::class.java) shouldBe 3
            jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
            dispatch(clock.instant().plusSeconds(1))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE status='SCHEDULED'", Int::class.java) shouldBe 3
            jdbc.update("UPDATE sessions SET deleted_at=? WHERE id=?", Timestamp.from(clock.instant()), f.session)
            dispatch(clock.instant().plusSeconds(1))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE status='CANCELED'", Int::class.java) shouldBe 3
            jdbc.update("UPDATE sessions SET deleted_at=NULL,session_type='TEAM',location_name=NULL WHERE id=?", f.session)
            dispatch(Instant.parse("2026-11-20T09:00:01Z"))
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", String::class.java) shouldBe "CANCELED"
        }
        then("20분 정기 세션에서는 동일 시각의 두 종류를 각각 논리 발송한다") {
            val f = fixture()
            jdbc.update("UPDATE sessions SET ends_at=starts_at+interval '20 minutes' WHERE id=?", f.session)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-21T05:10:00Z"))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 2
        }
        then("실제 FCM 호출 직전 체크인이 반영되면 전송을 생략하고 목록은 보존한다") {
            val f = fixture(); device(f); dispatch(clock.instant())
            var inspected = 0
            val changingSafety = NotificationSendSafetyPort {
                inspected++
                if (inspected == 2) jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method) VALUES (?,?,?,'PRESENT',?,'CODE')", f.generation, f.session, f.membership, Timestamp.from(Instant.parse("2026-11-21T05:10:00Z")))
                NotificationSafetyDecision.ALLOWED
            }
            val changing = NotificationPersistenceAdapter(jdbc, protector, changingSafety, DataSourceTransactionManager(jdbc.dataSource!!), clock)
            clock.at.set(Instant.parse("2026-11-21T05:10:00Z"))
            changing.dispatchDue(clock.instant(), 100, sender)
            sent shouldBe emptyList()
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_deliveries WHERE status='SKIPPED'", Int::class.java) shouldBe 1
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
        }
        then("claim 이후 같은 날 시작 시각이 바뀌면 전날 안내도 중단한다") {
            val f = fixture(); device(f); dispatch(clock.instant())
            var inspected = 0
            val changingSafety = NotificationSendSafetyPort {
                inspected++
                if (inspected == 2) jdbc.update("UPDATE sessions SET starts_at=starts_at+interval '1 hour',ends_at=ends_at+interval '1 hour' WHERE id=?", f.session)
                NotificationSafetyDecision.ALLOWED
            }
            val changing = NotificationPersistenceAdapter(jdbc, protector, changingSafety, DataSourceTransactionManager(jdbc.dataSource!!), clock)
            clock.at.set(Instant.parse("2026-11-20T09:00:00Z")); changing.dispatchDue(clock.instant(), 100, sender)
            sent shouldBe emptyList()
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", String::class.java) shouldBe "CANCELED"
            dispatch(clock.instant().plusSeconds(60))
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
        }
        then("여러 worker가 동시에 같은 일정을 처리해도 수신자와 기기 발송은 한 번이다") {
            val f = fixture(); device(f); dispatch(clock.instant())
            clock.at.set(Instant.parse("2026-11-20T09:00:00Z"))
            val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val calls = (1..2).map { java.util.concurrent.Callable { adapter.dispatchDue(clock.instant(), 100, sender) } }
                workers.invokeAll(calls, 15, java.util.concurrent.TimeUnit.SECONDS).forEach { it.get() }
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE user_id=?", Int::class.java, f.user) shouldBe 1
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_deliveries WHERE status='ACCEPTED'", Int::class.java) shouldBe 1
                sent.size shouldBe 1
            } finally { workers.shutdownNow(); check(workers.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) }
        }
        then("세션 기수의 PLAYER만 조회하고 다른 기수 소속과 미승인 계정은 제외한다") {
            val f = fixture()
            val otherGeneration = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (778,'다른 기수','2027-01-01','2027-12-31') RETURNING id", Long::class.java)!!
            player(f.copy(generation = otherGeneration), 30)
            val pending = player(f, 31)
            jdbc.update("UPDATE members SET review_status='PENDING',review_source=NULL,role=NULL,reviewed_by_staff_id=NULL,reviewed_at=NULL WHERE user_id=?", pending.first)
            dispatch(clock.instant()); dispatch(Instant.parse("2026-11-20T09:00:00Z"))
            jdbc.queryForList("SELECT user_id FROM notification_recipients", Long::class.java) shouldBe listOf(f.user)
        }
        then("종료 직전 재시도가 유효 기간을 넘기면 실패 대신 중단하고 다시 전송하지 않는다") {
            val f = fixture(); device(f); dispatch(clock.instant())
            clock.at.set(Instant.parse("2026-11-21T08:59:59Z"))
            val result = adapter.dispatchDue(clock.instant(), 100, PushSenderPort { PushResult.RETRYABLE_FAILURE })
            result.finalFailures shouldBe 0
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_deliveries WHERE status='SKIPPED'", Int::class.java) shouldBe 2
            dispatch(Instant.parse("2026-11-21T09:00:00Z"))
            sent shouldBe emptyList()
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE source='SESSION_REMINDER' AND status NOT IN ('CANCELED')", Int::class.java) shouldBe 0
        }
        then("일정이 미래로 변경된 미발송 취소만 재활성화하고 지난 예정 시각은 소급하지 않는다") {
            val f = fixture(); dispatch(clock.instant())
            jdbc.update("UPDATE sessions SET attendance_closed_at=? WHERE id=?", Timestamp.from(clock.instant()), f.session)
            dispatch(clock.instant().plusSeconds(1))
            jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", f.session)
            dispatch(Instant.parse("2026-11-20T09:00:01Z"))
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", String::class.java) shouldBe "CANCELED"
            jdbc.update("UPDATE sessions SET starts_at=starts_at+interval '1 day',ends_at=ends_at+interval '1 day' WHERE id=?", f.session)
            dispatch(clock.instant().plusSeconds(1))
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='DAY_BEFORE_REGULAR'", String::class.java) shouldBe "SCHEDULED"
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients", Int::class.java) shouldBe 0
        }

        then("재시도 때 결석 보고가 추가되면 lease 회수 후에도 발송하지 않는다") {
            val f = fixture(); device(f); dispatch(clock.instant())
            clock.at.set(Instant.parse("2026-11-21T05:10:00Z"))
            adapter.dispatchDue(clock.instant(), 100, PushSenderPort { PushResult.RETRYABLE_FAILURE })
            absent(f)
            jdbc.update("UPDATE notification_deliveries SET status='CLAIMED',lease_until=?,lease_owner=?", Timestamp.from(clock.instant().minusSeconds(1)), UUID.randomUUID())
            dispatch(clock.instant().plusSeconds(60))
            sent shouldBe emptyList()
            jdbc.queryForObject("SELECT status FROM notification_jobs WHERE reminder_kind='AFTER_REGULAR_START'", String::class.java) shouldBe "CANCELED"
        }
    }
})

private data class ReminderFixture(val generation: Long, val session: Long, val staff: Long, val user: Long, val member: Long, val membership: Long)
private class ReminderClock(initial: Instant) : Clock() {
    val at = AtomicReference(initial)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = at.get()
}
