package backend.yappplus.attendance.persistence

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
            Long::class.java, generation, Timestamp.from(Instant.now().minusSeconds(1800)), Timestamp.from(Instant.now().plusSeconds(1800)))!!
        val staff = StaffId(jdbc.queryForObject(
            "INSERT INTO staff(login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "attendance-${UUID.randomUUID()}")!!)
        val key = "attendance/team/${UUID.randomUUID()}"
        val presign = TeamPhotoPresignCommand(session, UserId(users.first()), "team.png", "image/png", 100, "checksum")
        photos.reserve(presign, key, Instant.now().plusSeconds(900))
        val submit = TeamPhotoSubmitCommand(session, UserId(users.first()), key, setOf(members.first()))
        val inspected = TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now())

        `when`("사진을 제출하고 운영진이 판단하기 전 마감을 시도하면") {
            val pending = photos.submit(submit, inspected)
            then("전체 팀원 기록을 만들고 미판단 마감을 거절한다") {
                pending.status shouldBe "PENDING"
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE session_id = ?", Long::class.java, session) shouldBe 2L
                shouldThrow<TeamPhotoPendingException> { attendance.close(GenerationId(generation), session, staff) }
            }
            then("운영진 승인 시 선택한 팀원만 제출 시각으로 출석 처리한다") {
                val service = TeamAttendancePhotoService(photos, UnusedTeamPhotoStorage(), transactionRunner, Clock.systemUTC())
                service.decide(TeamPhotoDecisionCommand(GenerationId(generation), session, pending.photoId, TeamPhotoDecision.APPROVED, null, staff)).status shouldBe "APPROVED"
                val decisions = jdbc.query("SELECT membership_id,photo_selected,applied,next_status FROM attendance_event_log WHERE photo_id=? ORDER BY membership_id",
                    { rs, _ -> listOf(rs.getLong(1), rs.getBoolean(2), rs.getBoolean(3), rs.getString(4)) }, pending.photoId)
                decisions shouldBe listOf(listOf(members.first(), true, true, "PRESENT"), listOf(members.last(), false, true, "ABSENT"))
                photos.list(GenerationId(generation), session).single().members.map { it.selected } shouldBe listOf(true, false)
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id = ? AND membership_id = ?", String::class.java, session, members.first()) shouldBe "PRESENT"
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id = ? AND membership_id = ?", String::class.java, session, members.last()) shouldBe "ABSENT"
                attendance.close(GenerationId(generation), session, staff)
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.first()) shouldBe -10
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.last()) shouldBe -20
                val correctedAt = jdbc.queryForObject("SELECT starts_at FROM sessions WHERE id = ?", Timestamp::class.java, session)!!.toInstant().plusSeconds(30)
                attendance.overrideStatus(GenerationId(generation), session, MembershipId(members.first()),
                    AttendancePresenceStatus.PRESENT, "도착 시각 정정", correctedAt, null, staff)
                jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE session_id = ? AND membership_id = ?", Int::class.java, session, members.first()) shouldBe 0
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_record_histories WHERE attendance_record_id = (SELECT id FROM attendance_records WHERE session_id = ? AND membership_id = ?)", Long::class.java, session, members.first()) shouldBe 1L
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at = clock_timestamp() - INTERVAL '7 months' WHERE id = ?", pending.photoId)
                photos.cleanupCandidates(Instant.now(), 10).map { it.imageKey } shouldBe listOf(key)
                photos.countOverdue(Instant.now()) shouldBe 1L
                photos.markDeleted(key)
                photos.cleanupCandidates(Instant.now(), 10) shouldBe emptyList()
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
        val staff = StaffId(jdbc.queryForObject("INSERT INTO staff(login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
            Long::class.java, "decision-${UUID.randomUUID()}")!!)
        val key = "attendance/team/${UUID.randomUUID()}"
        photos.reserve(TeamPhotoPresignCommand(session, UserId(users.first()), "team.png", "image/png", 100, "checksum"), key, Instant.now().plusSeconds(900))
        val pending = photos.submit(TeamPhotoSubmitCommand(session, UserId(users.first()), key, setOf(members.first())),
            TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now()))
        val service = TeamAttendancePhotoService(photos, UnusedTeamPhotoStorage(), transactionRunner, Clock.systemUTC())

        then("이미 운영진 정정을 받은 팀원과 출결 레코드가 없는 비PLAYER도 판단 사건에 포함하되 적용하지 않는다") {
            attendance.overrideStatus(GenerationId(generation), session, MembershipId(members[1]),
                AttendancePresenceStatus.ABSENT, "현장 확인", null, null, staff)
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
