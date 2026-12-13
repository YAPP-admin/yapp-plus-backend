package backend.yappplus.attendance.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.attendance.application.*
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import backend.yappplus.transaction.SpringTransactionRunner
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
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [TeamAttendancePhotoTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@Transactional
@ApplyExtension(SpringExtension::class)
internal class TeamAttendancePhotoIntegrationTest @Autowired constructor(
    private val photos: TeamPhotoPort,
    private val attendance: AdminAttendancePort,
    private val jdbc: JdbcTemplate,
    private val transactionRunner: SpringTransactionRunner,
) : BehaviorSpec({
    given("진행 중인 TEAM 세션과 같은 팀 PLAYER 두 명이 있으면") {
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (977, '사진테스트', '2026-01-01', '2026-12-31') RETURNING id",
            Long::class.java)!!
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '테스트 팀') RETURNING id", Long::class.java, generation)!!
        val users = (1..2).map { index ->
            jdbc.queryForObject(
                "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'APPLE', ?) RETURNING id",
                Long::class.java, "팀원$index", "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString())!!
        }
        val members = users.map { user ->
            jdbc.queryForObject(
                "INSERT INTO memberships(user_id, generation_id, joined_as, status, team_id, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', ?, now(), now()) RETURNING id",
                Long::class.java, user, generation, team)!!
        }
        val session = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at) VALUES (?, '팀 모임', 'TEAM', ?, ?) RETURNING id",
            Long::class.java, generation, Timestamp.from(Instant.now().minusSeconds(4 * 3600)), Timestamp.from(Instant.now().plusSeconds(1800)))!!
        val staff = StaffId(jdbc.queryForObject(
            "INSERT INTO staff(login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
            Long::class.java, "attendance-${UUID.randomUUID()}")!!)
        users.forEach { userId ->
            jdbc.update("""INSERT INTO members(user_id,review_status,review_source,role,reviewed_by_staff_id,reviewed_at)
                VALUES (?,'APPROVED','STAFF','PLAYER',?,CURRENT_TIMESTAMP)""", userId, staff.value)
        }
        val key = "attendance/team/${UUID.randomUUID()}"
        val presign = TeamPhotoPresignCommand(session, UserId(users.first()), "team.png", "image/png", 100, "checksum")
        photos.reserve(presign, key, Instant.now().plusSeconds(900))
        val submit = TeamPhotoSubmitCommand(session, UserId(users.first()), key, setOf(members.first()))
        val inspected = TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now())

        `when`("사진을 제출하고 운영진 승인으로 출석을 적용하면") {
            val pending = photos.submit(submit, inspected)
            then("판단 대기 사진과 전체 팀원 기록이 저장된다") {
                pending.status shouldBe "PENDING"
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE session_id = ?", Long::class.java, session) shouldBe 2L
            }
            then("운영진 승인 시 시작 후 3시간이 지나도 선택된 팀원은 정상 출석 처리한다") {
                val service = TeamAttendancePhotoService(photos, UnusedTeamPhotoStorage(), transactionRunner, Clock.systemUTC())
                service.decide(TeamPhotoDecisionCommand(GenerationId(generation), session, pending.photoId, TeamPhotoDecision.APPROVED, null, staff)).status shouldBe "APPROVED"
                jdbc.query("""SELECT r.user_id, j.push_title, j.navigation_target
                    FROM notification_jobs j JOIN notification_recipients r ON r.job_id = j.id
                    WHERE j.source='TEAM_PHOTO_APPROVAL' AND j.idempotency_key=?""",
                    { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) },
                    "team-photo-approval:${pending.photoId}") shouldBe
                    listOf(Triple(users.first(), "팀 세션 출석이 확인됐어요", "HOME"))
                val decisions = jdbc.query("SELECT membership_id,photo_selected,applied,next_status FROM attendance_event_log WHERE photo_id=? ORDER BY membership_id",
                    { rs, _ -> listOf(rs.getLong(1), rs.getBoolean(2), rs.getBoolean(3), rs.getString(4)) }, pending.photoId)
                decisions shouldBe listOf(listOf(members.first(), true, true, "PRESENT"), listOf(members.last(), false, true, "ABSENT"))
                photos.list(GenerationId(generation), session).single().members.map { it.selected } shouldBe listOf(true, false)
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id = ? AND membership_id = ?", String::class.java, session, members.first()) shouldBe "PRESENT"
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id = ? AND membership_id = ?", String::class.java, session, members.last()) shouldBe "ABSENT"
                val movedTeam = jdbc.queryForObject(
                    "INSERT INTO teams(generation_id,name) VALUES (?,'이동 팀') RETURNING id",
                    Long::class.java, generation,
                )!!
                jdbc.update("UPDATE memberships SET team_id = ? WHERE id = ?", movedTeam, members.last())
                shouldThrow<TeamPhotoUnavailableException> {
                    photos.reserve(presign.copy(userId = UserId(users.last())), "attendance/team/${UUID.randomUUID()}",
                        Instant.now().plusSeconds(900))
                }
                jdbc.update("UPDATE memberships SET team_id = ? WHERE id = ?", team, members.last())
                val staffGeneration = GenerationId(generation)
                val attending = MembershipId(members.first())
                attendance.list(staffGeneration, session, null, 20).items.first().let {
                    it.scoreDelta shouldBe 0
                    it.checkedInAt shouldBe pending.submittedAt
                }
                attendance.overrideStatus(staffGeneration, session, attending, setOf(StaffAttendanceSelection.UNEXCUSED_LATE_THREE_HOUR), "운영진 우선", staff)
                attendance.list(staffGeneration, session, null, 20).items.first().scoreDelta shouldBe -14
                attendance.overrideStatus(staffGeneration, session, attending, emptySet(), null, staff)
                attendance.list(staffGeneration, session, null, 20).items.first().scoreDelta shouldBe 0
                // An older running version may have recorded the approval without the new score flag.
                jdbc.update("""UPDATE attendance_records SET presence_status='LATE_THREE_HOUR',normal_present_from_team_photo=FALSE
                    WHERE session_id=? AND membership_id=?""", session, members.first())
                jdbc.update("UPDATE sessions SET ends_at=clock_timestamp()-interval '1 millisecond' WHERE id=?", session)
                attendance.close(GenerationId(generation), session, staff)
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.first()) shouldBe 0
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.last()) shouldBe -20
                val historyCount = jdbc.queryForObject("SELECT COUNT(*) FROM attendance_record_histories WHERE attendance_record_id = (SELECT id FROM attendance_records WHERE session_id = ? AND membership_id = ?)", Long::class.java, session, members.first())
                attendance.overrideStatus(GenerationId(generation), session, MembershipId(members.first()),
                    setOf(StaffAttendanceSelection.ABSENT), "운영진 확인", staff)
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.first()) shouldBe -12
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_record_histories WHERE attendance_record_id = (SELECT id FROM attendance_records WHERE session_id = ? AND membership_id = ?)", Long::class.java, session, members.first()) shouldBe requireNotNull(historyCount) + 1
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at = clock_timestamp() - INTERVAL '7 months' WHERE id = ?", pending.photoId)
                photos.cleanupCandidates(Instant.now(), 10).map { it.imageKey } shouldBe listOf(key)
                photos.countOverdue(Instant.now()) shouldBe 1L
                photos.markDeleted(key)
                photos.cleanupCandidates(Instant.now(), 10) shouldBe emptyList()
                jdbc.update("UPDATE sessions SET deleted_at=clock_timestamp() WHERE id=?", session)
                val rejectedSession = jdbc.queryForObject(
                    "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'거절 세션','TEAM',clock_timestamp() - INTERVAL '30 minutes',clock_timestamp() + INTERVAL '30 minutes') RETURNING id",
                    Long::class.java, generation)!!
                val rejectedKey = "attendance/team/${UUID.randomUUID()}"
                photos.reserve(TeamPhotoPresignCommand(rejectedSession, UserId(users.first()), "team.png", "image/png", 100, "checksum"),
                    rejectedKey, Instant.now().plusSeconds(900))
                val rejected = photos.submit(TeamPhotoSubmitCommand(rejectedSession, UserId(users.first()), rejectedKey, setOf(members.first())),
                    TeamPhotoInspect("image/png", 100, "checksum", "version-2", Instant.now()))
                service.decide(TeamPhotoDecisionCommand(GenerationId(generation), rejectedSession, rejected.photoId,
                    TeamPhotoDecision.REJECTED, "사진에 얼굴이 없음", staff)).status shouldBe "REJECTED"
                val rejectedEvents = jdbc.query("SELECT photo_selected,applied,next_status FROM attendance_event_log WHERE photo_id=? ORDER BY membership_id",
                    { rs, _ -> listOf(rs.getBoolean(1), rs.getBoolean(2), rs.getString(3)) }, rejected.photoId)
                rejectedEvents shouldBe listOf(listOf(true, false, null), listOf(false, false, null))
            }
        }
    }

    given("팀 사진 제출 후 팀원의 상태와 운영진 판정이 달라지면") {
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (978, '판정이력', '2027-01-01', '2027-12-31') RETURNING id",
            Long::class.java)!!
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '판정 팀') RETURNING id", Long::class.java, generation)!!
        val users = (1..3).map { index ->
            jdbc.queryForObject("INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'APPLE', ?) RETURNING id",
                Long::class.java, "판정팀원$index", "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString())!!
        }
        val members = users.map { user ->
            jdbc.queryForObject("INSERT INTO memberships(user_id, generation_id, joined_as, status, team_id, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', ?, now(), now()) RETURNING id",
                Long::class.java, user, generation, team)!!
        }
        val session = jdbc.queryForObject("INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at) VALUES (?, '판정 세션', 'TEAM', clock_timestamp() - INTERVAL '30 minutes', clock_timestamp() + INTERVAL '30 minutes') RETURNING id",
            Long::class.java, generation)!!
        val staff = StaffId(jdbc.queryForObject("INSERT INTO staff(login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
            Long::class.java, "decision-${UUID.randomUUID()}")!!)
        val key = "attendance/team/${UUID.randomUUID()}"
        photos.reserve(TeamPhotoPresignCommand(session, UserId(users.first()), "team.png", "image/png", 100, "checksum"), key, Instant.now().plusSeconds(900))
        val pending = photos.submit(TeamPhotoSubmitCommand(session, UserId(users.first()), key, setOf(members.first())),
            TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now()))
        val service = TeamAttendancePhotoService(photos, UnusedTeamPhotoStorage(), transactionRunner, Clock.systemUTC())

        then("이미 운영진 정정을 받은 팀원과 출결 레코드가 없는 비PLAYER도 판단 사건에 포함하되 적용하지 않는다") {
            attendance.overrideStatus(GenerationId(generation), session, MembershipId(members[1]),
                setOf(StaffAttendanceSelection.ABSENT), "현장 확인", staff)
            jdbc.update("UPDATE memberships SET status='OB', status_changed_at=clock_timestamp() WHERE id=?", members[2])
            jdbc.update("DELETE FROM attendance_records WHERE session_id=? AND membership_id=?", session, members[2])
            service.decide(TeamPhotoDecisionCommand(GenerationId(generation), session, pending.photoId, TeamPhotoDecision.APPROVED, null, staff))
            val rows = jdbc.query("SELECT membership_id,photo_selected,applied,next_status FROM attendance_event_log WHERE photo_id=? ORDER BY membership_id",
                { rs, _ -> listOf(rs.getLong(1), rs.getBoolean(2), rs.getBoolean(3), rs.getString(4)) }, pending.photoId)
            rows shouldBe listOf(listOf(members[0], true, true, "PRESENT"), listOf(members[1], false, false, null),
                listOf(members[2], false, false, null))
            jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id=? AND membership_id=?", String::class.java,
                session, members[1]) shouldBe "ABSENT"
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresTeamAttendancePhotoAdapter::class, PostgresAdminAttendanceAdapter::class, PostgresAttendanceEventAdapter::class, SpringTransactionRunner::class)
internal class TeamAttendancePhotoTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private class UnusedTeamPhotoStorage : TeamPhotoStoragePort {
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: java.time.Duration): TeamPhotoUploadUrl = error("unused")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("unused")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("unused")
    override fun presignGet(imageKey: String, versionId: String, ttl: java.time.Duration): String = error("unused")
    override fun deleteAllVersions(imageKey: String): Unit = error("unused")
}

@SpringBootTest(classes = [TeamAttendancePhotoTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class TeamAttendancePhotoWindowIntegrationTest @Autowired constructor(
    private val photos: TeamPhotoPort,
    private val jdbc: JdbcTemplate,
    private val transactions: SpringTransactionRunner,
) : BehaviorSpec({
    fun dbNow() = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)!!.toInstant()

    given("TEAM 세션 사진 예약과 최종 제출의 DB 시간창") {
        then("시작 후 제출하고 시작 전·종료 후·마감 후에는 예약과 제출을 거절한다") {
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (979,'창테스트','2500-01-01','2500-12-31') RETURNING id", Long::class.java)!!
            val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'창 팀') RETURNING id", Long::class.java, generation)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('창회원',?,'APPLE',?) RETURNING id",
                Long::class.java, "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString())!!
            val member = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',?,clock_timestamp(),clock_timestamp()) RETURNING id",
                Long::class.java, user, generation, team)!!
            val sessions = mutableListOf<Long>()
            fun session(start: String, end: String): Long = jdbc.queryForObject(
                "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'창 세션','TEAM',clock_timestamp() + (? || ' minutes')::interval,clock_timestamp() + (? || ' minutes')::interval) RETURNING id",
                Long::class.java, generation, start, end)!!.also(sessions::add)
            fun retire(id: Long) {
                jdbc.update("UPDATE sessions SET deleted_at=clock_timestamp() WHERE id=?", id)
            }
            fun reserve(id: Long, key: String) = photos.reserve(
                TeamPhotoPresignCommand(id, UserId(user), "team.png", "image/png", 100, "checksum"), key, dbNow().plusSeconds(900))
            fun submit(id: Long, key: String) = transactions.required {
                photos.submit(TeamPhotoSubmitCommand(id, UserId(user), key, setOf(member)),
                    TeamPhotoInspect("image/png", 100, "checksum", "version-1", dbNow()))
            }
            try {
                val early = session("-10", "70")
                val earlyKey = "attendance/team/${UUID.randomUUID()}"
                reserve(early, earlyKey)
                val submitted = submit(early, earlyKey)
                (submitted.submittedAt >= jdbc.queryForObject("SELECT starts_at FROM sessions WHERE id=?", Timestamp::class.java, early)!!.toInstant()) shouldBe true
                jdbc.queryForObject("SELECT submitted_at FROM team_attendance_photo_uploads WHERE image_key=?", Timestamp::class.java, earlyKey)!!.toInstant() shouldBe submitted.submittedAt

                retire(early)
                val tooEarly = session("10", "90")
                shouldThrow<TeamPhotoUnavailableException> { reserve(tooEarly, "attendance/team/${UUID.randomUUID()}") }
                retire(tooEarly)
                val reservedBeforeChange = session("-10", "70")
                val changedKey = "attendance/team/${UUID.randomUUID()}"
                reserve(reservedBeforeChange, changedKey)
                jdbc.update("UPDATE sessions SET starts_at=clock_timestamp()+INTERVAL '30 minutes', ends_at=clock_timestamp()+INTERVAL '90 minutes' WHERE id=?", reservedBeforeChange)
                shouldThrow<TeamPhotoUnavailableException> { submit(reservedBeforeChange, changedKey) }
                retire(reservedBeforeChange)
                val ended = session("-90", "-30")
                shouldThrow<TeamPhotoUnavailableException> { reserve(ended, "attendance/team/${UUID.randomUUID()}") }
                retire(ended)
                jdbc.update("UPDATE sessions SET deleted_at=NULL, starts_at=clock_timestamp()-INTERVAL '90 minutes', ends_at=clock_timestamp()-INTERVAL '30 minutes' WHERE id=?", reservedBeforeChange)
                shouldThrow<TeamPhotoUnavailableException> { submit(reservedBeforeChange, changedKey) }
                retire(reservedBeforeChange)
                val closed = session("-10", "50")
                val closedKey = "attendance/team/${UUID.randomUUID()}"
                reserve(closed, closedKey)
                jdbc.update("UPDATE sessions SET attendance_closed_at=clock_timestamp() WHERE id=?", closed)
                shouldThrow<TeamPhotoUnavailableException> { reserve(closed, "attendance/team/${UUID.randomUUID()}") }
                shouldThrow<TeamPhotoUnavailableException> { submit(closed, closedKey) }
                jdbc.queryForObject("SELECT COUNT(*) FROM team_attendance_photos WHERE session_id=?", Long::class.java, tooEarly) shouldBe 0L
            } finally {
                sessions.forEach { id ->
                    jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", id)
                    jdbc.update("DELETE FROM team_attendance_photo_members WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", id)
                    jdbc.update("DELETE FROM team_attendance_photos WHERE session_id=?", id)
                    jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE session_id=?", id)
                    jdbc.update("DELETE FROM attendance_records WHERE session_id=?", id)
                    jdbc.update("DELETE FROM sessions WHERE id=?", id)
                }
                jdbc.update("DELETE FROM memberships WHERE id=?", member)
                jdbc.update("DELETE FROM users WHERE id=?", user)
                jdbc.update("DELETE FROM teams WHERE id=?", team)
                jdbc.update("DELETE FROM generations WHERE id=?", generation)
            }
        }

        then("업로드 예약 잠금 대기 중 종료되면 기존 사진과 예약 및 새 출결을 모두 보존한다") {
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (980,'잠금창테스트','2501-01-01','2501-12-31') RETURNING id", Long::class.java)!!
            val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'잠금 팀') RETURNING id", Long::class.java, generation)!!
            val users = mutableListOf<Long>()
            fun newMember(name: String): Pair<Long, Long> {
                val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'APPLE',?) RETURNING id",
                    Long::class.java, name, "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString())!!
                users += user
                val member = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',?,clock_timestamp(),clock_timestamp()) RETURNING id",
                    Long::class.java, user, generation, team)!!
                return user to member
            }
            val (user, member) = newMember("잠금 업로더")
            val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'잠금 세션','TEAM',clock_timestamp()-INTERVAL '10 minutes',clock_timestamp()+INTERVAL '60 minutes') RETURNING id",
                Long::class.java, generation)!!
            val oldKey = "attendance/team/${UUID.randomUUID()}"
            val newKey = "attendance/team/${UUID.randomUUID()}"
            val pool = Executors.newFixedThreadPool(2)
            val locked = CountDownLatch(1)
            val release = CountDownLatch(1)
            try {
                photos.reserve(TeamPhotoPresignCommand(session, UserId(user), "team.png", "image/png", 100, "checksum"), oldKey, dbNow().plusSeconds(900))
                val old = transactions.required {
                    photos.submit(TeamPhotoSubmitCommand(session, UserId(user), oldKey, setOf(member)),
                        TeamPhotoInspect("image/png", 100, "checksum", "version-old", dbNow()))
                }
                val (_, newMember) = newMember("잠금 신규팀원")
                photos.reserve(TeamPhotoPresignCommand(session, UserId(user), "team.png", "image/png", 100, "checksum"), newKey, dbNow().plusSeconds(900))
                val blocker = pool.submit {
                    transactions.required {
                        jdbc.queryForObject("SELECT id FROM team_attendance_photo_uploads WHERE image_key=? FOR UPDATE", Long::class.java, newKey)
                        locked.countDown()
                        check(release.await(15, TimeUnit.SECONDS))
                    }
                }
                check(locked.await(5, TimeUnit.SECONDS))
                jdbc.update("UPDATE sessions SET ends_at=clock_timestamp()+INTERVAL '6 seconds' WHERE id=?", session)
                val worker = pool.submit {
                    transactions.required {
                        jdbc.execute("SET LOCAL application_name = 'team-window-submit'")
                        photos.submit(TeamPhotoSubmitCommand(session, UserId(user), newKey, setOf(member)),
                            TeamPhotoInspect("image/png", 100, "checksum", "version-new", dbNow()))
                    }
                }
                val endsAt = jdbc.queryForObject("SELECT ends_at FROM sessions WHERE id=?", Timestamp::class.java, session)!!.toInstant()
                var waiting = false
                while (dbNow().isBefore(endsAt.minusMillis(250))) {
                    waiting = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE application_name='team-window-submit' AND wait_event_type='Lock')", Boolean::class.java) == true
                    if (waiting) break
                    Thread.sleep(25)
                }
                waiting shouldBe true
                while (dbNow().isBefore(endsAt.plusMillis(50))) Thread.sleep(25)
                release.countDown()
                val failure = shouldThrow<ExecutionException> { worker.get(10, TimeUnit.SECONDS) }
                (failure.cause is TeamPhotoUnavailableException) shouldBe true
                blocker.get(10, TimeUnit.SECONDS)
                jdbc.queryForObject("SELECT status FROM team_attendance_photos WHERE id=?", String::class.java, old.photoId) shouldBe "PENDING"
                jdbc.queryForObject("SELECT COUNT(*) FROM team_attendance_photos WHERE session_id=?", Long::class.java, session) shouldBe 1L
                jdbc.queryForObject("SELECT submitted_at FROM team_attendance_photo_uploads WHERE image_key=?", Timestamp::class.java, newKey) shouldBe null
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE session_id=? AND membership_id=?", Long::class.java, session, newMember) shouldBe 0L
            } finally {
                release.countDown()
                pool.shutdown()
                pool.awaitTermination(15, TimeUnit.SECONDS)
                jdbc.update("DELETE FROM attendance_event_log WHERE session_id=?", session)
                jdbc.update("DELETE FROM team_attendance_photo_members WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", session)
                jdbc.update("DELETE FROM team_attendance_photos WHERE session_id=?", session)
                jdbc.update("DELETE FROM team_attendance_photo_uploads WHERE session_id=?", session)
                jdbc.update("DELETE FROM attendance_records WHERE session_id=?", session)
                jdbc.update("DELETE FROM sessions WHERE id=?", session)
                jdbc.update("DELETE FROM memberships WHERE generation_id=?", generation)
                users.forEach { jdbc.update("DELETE FROM users WHERE id=?", it) }
                jdbc.update("DELETE FROM teams WHERE id=?", team)
                jdbc.update("DELETE FROM generations WHERE id=?", generation)
            }
        }
    }
})
