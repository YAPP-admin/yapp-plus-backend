package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AttendanceAutoClosePort
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.DueAttendanceClose
import backend.yappplus.attendance.application.TeamPhotoDecision
import backend.yappplus.attendance.application.TeamPhotoDecisionCommand
import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoPort
import backend.yappplus.attendance.application.TeamPhotoPresignCommand
import backend.yappplus.attendance.application.TeamPhotoSubmitCommand
import backend.yappplus.transaction.SpringTransactionRunner
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [TeamAttendancePhotoTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AttendanceAutoCloseIntegrationTest @Autowired constructor(
    private val photos: TeamPhotoPort,
    private val attendance: AdminAttendancePort,
    private val automatic: AttendanceAutoClosePort,
    private val jdbc: JdbcTemplate,
    private val transaction: SpringTransactionRunner,
) : FunSpec({
    test("종료 자동 마감은 대기 사진만 승인하고 선택 출석을 정상 반영하며 운영진 정정은 우선한다") {
        val generation = GenerationId(jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
            VALUES (6412,'마감 검증','2041-01-01','2041-12-31') RETURNING id""", Long::class.java)!!)
        val staff = StaffId(jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('test-password',gen_salt('bf',12))) RETURNING id",
            Long::class.java, "auto-close-${UUID.randomUUID()}")!!)
        val teams = (1..2).map { index ->
            jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,?) RETURNING id",
                Long::class.java, generation.value, "마감 팀 $index")!!
        }
        val members = (1..4).map { index ->
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES (?,?,'APPLE',?) RETURNING id""", Long::class.java, "마감 회원 $index", "+82109000021$index", UUID.randomUUID().toString())!!
            val member = jdbc.queryForObject("""INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,joined_at,status_changed_at)
                VALUES (?,?,'PLAYER','PLAYER',?,clock_timestamp(),clock_timestamp()) RETURNING id""",
                Long::class.java, user, generation.value, teams[if (index == 4) 1 else 0])!!
            user to member
        }
        val session = jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at)
            VALUES (?,'마감 세션','TEAM',clock_timestamp()-interval '30 minutes',clock_timestamp()+interval '30 minutes') RETURNING id""",
            Long::class.java, generation.value)!!
        val historical = jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at)
            SELECT ?,'이전 세션','TEAM',activated_at-interval '2 hours',activated_at-interval '1 hour'
            FROM attendance_auto_close_activation RETURNING id""", Long::class.java, generation.value)!!
        fun submit(index: Int, selected: Set<Long>): Long {
            val user = UserId(members[index].first)
            val key = "attendance/team/${UUID.randomUUID()}"
            photos.reserve(TeamPhotoPresignCommand(session, user, "photo.png", "image/png", 100, "checksum"), key, Instant.now().plusSeconds(900))
            return photos.submit(TeamPhotoSubmitCommand(session, user, key, selected),
                TeamPhotoInspect("image/png", 100, "checksum", "test-version", Instant.now())).photoId
        }
        val pending = submit(0, setOf(members[0].second, members[2].second))
        val rejected = submit(3, setOf(members[3].second))
        transaction.required {
            photos.decide(TeamPhotoDecisionCommand(generation, session, rejected, TeamPhotoDecision.REJECTED, "얼굴 확인 불가", staff))
        }
        attendance.overrideStatus(generation, session, MembershipId(members[2].second),
            setOf(StaffAttendanceSelection.UNEXCUSED_ABSENT), "수동 결석", staff)
        val target = DueAttendanceClose(generation, session)
        automatic.closeIfDue(target) shouldBe false
        automatic.closeIfDue(DueAttendanceClose(generation, historical)) shouldBe false
        jdbc.update("UPDATE sessions SET ends_at = clock_timestamp() - interval '1 microsecond' WHERE id=?", session)
        automatic.findDueAttendanceCloses(100).filter { it.generationId == generation } shouldBe listOf(target)

        val rollbackGuard = "ck_test_auto_photo_rollback"
        jdbc.execute("ALTER TABLE attendance_event_log ADD CONSTRAINT $rollbackGuard CHECK (session_id <> $session OR NOT automatic_photo_decision) NOT VALID")
        try {
            shouldThrow<AttendancePersistenceException> { automatic.closeIfDue(target) }
            jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?", Timestamp::class.java, session) shouldBe null
            jdbc.queryForObject("SELECT status FROM team_attendance_photos WHERE id=?", String::class.java, pending) shouldBe "PENDING"
        } finally {
            jdbc.execute("ALTER TABLE attendance_event_log DROP CONSTRAINT $rollbackGuard")
        }

        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<Boolean> { check(ready.await(5, TimeUnit.SECONDS)); automatic.closeIfDue(target) }
            val second = executor.submit<Boolean> { check(ready.await(5, TimeUnit.SECONDS)); automatic.closeIfDue(target) }
            ready.countDown()
            listOf(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)).count { it } shouldBe 1
        } finally {
            executor.shutdownNow()
        }

        val photo = jdbc.queryForMap("SELECT status,automatically_approved,decision_by_staff_id,submitted_at,decision_at FROM team_attendance_photos WHERE id=?", pending)
        photo["status"] shouldBe "APPROVED"
        photo["automatically_approved"] shouldBe true
        photo["decision_by_staff_id"] shouldBe null
        jdbc.queryForObject("SELECT status FROM team_attendance_photos WHERE id=?", String::class.java, rejected) shouldBe "REJECTED"
        val results = jdbc.query("SELECT score_delta, checked_in_at FROM attendance_records WHERE session_id=? ORDER BY membership_id",
            { rs, _ -> rs.getInt(1) to rs.getTimestamp(2) }, session)
        results shouldBe listOf(0 to photo["submitted_at"], -20 to null, -20 to null, -20 to null)
        val decisions = jdbc.query("""SELECT applied,automatic_photo_decision,actor_staff_id FROM attendance_event_log
            WHERE photo_id=? ORDER BY membership_id""",
            { rs, _ -> Triple(rs.getBoolean(1), rs.getBoolean(2), rs.getObject(3)) }, pending)
        decisions shouldBe listOf(Triple(true, true, null), Triple(true, true, null), Triple(false, true, null))
        val closedAt = jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?", Timestamp::class.java, session)
        closedAt shouldBe photo["decision_at"]
        attendance.close(generation, session, staff)
        jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?", Timestamp::class.java, session) shouldBe closedAt
    }
})
