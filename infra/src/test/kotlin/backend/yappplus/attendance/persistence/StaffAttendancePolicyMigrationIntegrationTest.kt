package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.application.AttendancePersistenceException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer

class StaffAttendancePolicyMigrationIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    beforeSpec { postgres.start() }
    afterSpec { postgres.stop() }
    test("V48 기록과 감사 시각 및 마감 점수는 V49에서 바뀌지 않고 원래 규칙 1로 복원된다") {
        fun flyway(version: String? = null) = Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration").apply { version?.let { target(MigrationVersion.fromVersion(it)) } }.load()
        flyway("48").migrate()
        val jdbc = JdbcTemplate(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99189,'버전 보존','2600-01-01','2600-12-31') RETURNING id", Long::class.java)!!
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증','+821019189001','GOOGLE','manual-version-upgrade') RETURNING id", Long::class.java)!!
        val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
        val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('manual-version',crypt('test',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
        val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,attendance_closed_at) VALUES (?,'기존 마감','TEAM',now(),now()+interval '5 hours',now()) RETURNING id", Long::class.java, generation)!!
        val record = jdbc.queryForObject("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,staff_override_status,checked_in_at,early_leave_at,verification_method,score_delta) VALUES (?,?,?,'LATE_ONE_HOUR','LATE_ONE_HOUR',now()+interval '3 hours 1 minute',now()+interval '4 hours','CODE',-24) RETURNING id", Long::class.java, generation, session, membership)!!
        val history = jdbc.queryForObject("INSERT INTO attendance_record_histories(attendance_record_id,generation_id,presence_status,checked_in_at,verification_method,score_delta,change_reason,changed_by_staff_id,changed_at) SELECT id,generation_id,presence_status,checked_in_at,verification_method,score_delta,'이전 사실',?,now() FROM attendance_records WHERE id=? RETURNING id", Long::class.java, staff, record)!!
        val before = jdbc.queryForMap("SELECT checked_in_at,early_leave_at,score_delta,staff_override_status FROM attendance_records WHERE id=?", record)
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'이전 사진 팀') RETURNING id", Long::class.java, generation)!!
        fun previousApprovedPhoto(closed: Boolean): Long {
            val teamSession = jdbc.queryForObject(
                """INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,attendance_closed_at)
                   VALUES (?,'이전 사진','TEAM',CASE WHEN ? THEN now()-interval '53 hours' ELSE now()-interval '29 hours' END,
                       CASE WHEN ? THEN now()-interval '47 hours' ELSE now()-interval '23 hours' END,
                       CASE WHEN ? THEN now() ELSE NULL END) RETURNING id""",
                Long::class.java, generation, closed, closed, closed,
            )!!
            val key = "attendance/team/legacy-approved-$teamSession"
            val upload = jdbc.queryForObject("""INSERT INTO team_attendance_photo_uploads(
                    generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at,submitted_at)
                VALUES (?,?,?,?,?,'image/png',4,'checksum',now()+interval '1 hour',now()) RETURNING id""",
                Long::class.java, generation, teamSession, team, membership, key)!!
            val photo = jdbc.queryForObject("""INSERT INTO team_attendance_photos(
                    upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,
                    content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at,status,decision_by_staff_id,decision_at)
                VALUES (?,?,?,?,?,?,'legacy','image/png',4,'checksum',now(),now(),'APPROVED',?,now()) RETURNING id""",
                Long::class.java, upload, generation, teamSession, team, membership, key, staff)!!
            jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?, '검증',TRUE)", photo, membership)
            return jdbc.queryForObject("""INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,
                   checked_in_at,verification_method,score_delta)
               SELECT generation_id,session_id,?,'LATE_THREE_HOUR',submitted_at,'TEAM',? FROM team_attendance_photos
               WHERE id=? RETURNING id""", Long::class.java, membership, if (closed) -20 else null, photo)!!
        }
        val openApproved = previousApprovedPhoto(false)
        val closedApproved = previousApprovedPhoto(true)
        val priorPhotoTimes = jdbc.queryForMap("SELECT checked_in_at FROM attendance_records WHERE id=?", openApproved)
        flyway().migrate()
        jdbc.queryForMap("SELECT checked_in_at FROM attendance_records WHERE id=?", openApproved) shouldBe priorPhotoTimes
        jdbc.queryForObject("SELECT normal_present_from_team_photo FROM attendance_records WHERE id=?", Boolean::class.java, openApproved) shouldBe true
        jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, openApproved) shouldBe "PRESENT"
        jdbc.queryForObject("SELECT normal_present_from_team_photo FROM attendance_records WHERE id=?", Boolean::class.java, closedApproved) shouldBe false
        jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE id=?", String::class.java, closedApproved) shouldBe "LATE_THREE_HOUR"
        jdbc.queryForObject("SELECT score_delta FROM attendance_records WHERE id=?", Int::class.java, closedApproved) shouldBe -20
        jdbc.queryForMap("SELECT checked_in_at,early_leave_at,score_delta,staff_override_status FROM attendance_records WHERE id=?", record) shouldBe before
        jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_records WHERE id=?", Int::class.java, record) shouldBe 1
        jdbc.queryForObject("SELECT staff_override_policy_version FROM attendance_record_histories WHERE id=?", Int::class.java, history) shouldBe 1
        jdbc.queryForObject("SELECT staff_override_status FROM attendance_record_histories WHERE id=?", String::class.java, history) shouldBe null
        shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE attendance_records SET staff_override_policy_version=3 WHERE id=?", record) }
        shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE attendance_record_histories SET staff_override_policy_version=0 WHERE id=?", history) }
        shouldThrow<DataIntegrityViolationException> { jdbc.update("UPDATE attendance_record_histories SET staff_override_status='UNKNOWN' WHERE id=?", history) }
        attendanceScorePolicyVersion(1) shouldBe AttendanceScorePolicyVersion.LEGACY
        attendanceScorePolicyVersion(2) shouldBe AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS
        attendanceScorePolicyVersion(3) shouldBe AttendanceScorePolicyVersion.STAFF_EXPLICIT_SELECTION
        shouldThrow<AttendancePersistenceException> { attendanceScorePolicyVersion(4) }
        flyway().validate()
    }
})
