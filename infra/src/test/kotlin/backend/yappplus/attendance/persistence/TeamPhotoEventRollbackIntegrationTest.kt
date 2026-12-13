package backend.yappplus.attendance.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.application.*
import backend.yappplus.transaction.SpringTransactionRunner
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [TeamAttendancePhotoTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class TeamPhotoEventRollbackIntegrationTest @Autowired constructor(
    private val photos: TeamPhotoPort,
    private val transactions: SpringTransactionRunner,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("팀 사진 승인 중 사건 기록 삽입이 실패하면") {
        then("서비스 트랜잭션이 사진 판정과 팀원 출결을 함께 롤백한다") {
            val marker = UUID.randomUUID().toString()
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (97156,'팀 롤백',DATE '2028-01-01',DATE '2028-12-31') RETURNING id",
                Long::class.java)!!
            val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'롤백 팀') RETURNING id", Long::class.java, generation)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('팀원',?,'APPLE',?) RETURNING id",
                Long::class.java, "+8210${marker.filter(Char::isDigit).padEnd(8, '0').take(8)}", marker)!!
            val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',?,now(),now()) RETURNING id",
                Long::class.java, user, generation, team)!!
            val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'팀 롤백 세션','TEAM',clock_timestamp()-INTERVAL '30 minutes',clock_timestamp()+INTERVAL '30 minutes') RETURNING id",
                Long::class.java, generation)!!
            val staff = StaffId(jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id",
                Long::class.java, "team-rollback-$marker")!!)
            val key = "attendance/team/$marker"
            photos.reserve(TeamPhotoPresignCommand(session, UserId(user), "team.png", "image/png", 100, "checksum"), key, Instant.now().plusSeconds(900))
            val submitted = transactions.required {
                photos.submit(TeamPhotoSubmitCommand(session, UserId(user), key, setOf(membership)),
                    TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now()))
            }
            val service = TeamAttendancePhotoService(photos, UnusedTeamPhotoStorageForRollback(), transactions, Clock.systemUTC())
            jdbc.execute("CREATE FUNCTION reject_team_event_test() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RAISE EXCEPTION ''event rejected''; END'")
            jdbc.execute("CREATE TRIGGER reject_team_event_test BEFORE INSERT ON attendance_event_log FOR EACH ROW EXECUTE FUNCTION reject_team_event_test()")
            try {
                shouldThrow<AttendancePersistenceException> {
                    service.decide(TeamPhotoDecisionCommand(GenerationId(generation), session, submitted.photoId,
                        TeamPhotoDecision.APPROVED, null, staff))
                }
                jdbc.queryForObject("SELECT status FROM team_attendance_photos WHERE id=?", String::class.java,
                    submitted.photoId) shouldBe "PENDING"
                jdbc.queryForObject("SELECT presence_status FROM attendance_records WHERE session_id=? AND membership_id=?",
                    String::class.java, session, membership) shouldBe "UNDECIDED"
                jdbc.queryForObject("SELECT count(*) FROM attendance_event_log WHERE photo_id=?", Long::class.java,
                    submitted.photoId) shouldBe 0L
            } finally {
                jdbc.execute("DROP TRIGGER IF EXISTS reject_team_event_test ON attendance_event_log")
                jdbc.execute("DROP FUNCTION IF EXISTS reject_team_event_test()")
            }
            service.decide(TeamPhotoDecisionCommand(GenerationId(generation), session, submitted.photoId,
                TeamPhotoDecision.APPROVED, null, staff)).status shouldBe "APPROVED"
        }
    }
})

private class UnusedTeamPhotoStorageForRollback : TeamPhotoStoragePort {
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: java.time.Duration): TeamPhotoUploadUrl = error("unused")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("unused")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("unused")
    override fun presignGet(imageKey: String, versionId: String, ttl: java.time.Duration): String = error("unused")
    override fun deleteAllVersions(imageKey: String): Unit = error("unused")
}
