package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.application.*
import backend.yappplus.user.GenerationId
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DelegatingDataSource
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(classes = [TeamAttendancePhotoTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    "spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=1000",
])
@ApplyExtension(SpringExtension::class)
internal class TeamAttendancePhotoSingleConnectionIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate, private val dataSource: DataSource,
) : BehaviorSpec({
    fun adapter(recorded: PhotoRecordingDataSource): PostgresTeamAttendancePhotoAdapter {
        val query = JdbcTemplate(recorded)
        return PostgresTeamAttendancePhotoAdapter(query, PostgresAttendanceEventAdapter(query))
    }
    given("외부 트랜잭션이 없는 단일 연결 풀의 팀 사진 조회") {
        then("복수 사진·팀원·보고를 네 SQL로 조합하며 사진별 선택과 최신 종류별 보고를 유지한다") {
            val pool = dataSource as HikariDataSource
            pool.maximumPoolSize shouldBe 1
            PhotoSinglePoolFixture(jdbc).use { f ->
                val old = f.photo("REPLACED", true, f.now.minusSeconds(10))
                val rejected = f.photo("REJECTED", false, f.now)
                val approved = f.photo("APPROVED", true, f.now)
                val pending = f.photo("PENDING", false, f.now)
                f.report(0, "ONE_HOUR_LATE", "과거 지각", f.now.minusSeconds(1))
                f.report(0, "THREE_HOUR_LATE", "동일 시각 이전", f.now)
                f.report(0, "LATE", null, f.now)
                f.report(0, "EARLY_LEAVE", "조퇴 사유", f.now)
                f.report(1, "ABSENT", "", f.now)
                jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status) VALUES (?,?,?,'LATE_ONE_HOUR')", f.generation, f.session, f.members[1])
                val recorded = PhotoRecordingDataSource(dataSource)
                val rows = adapter(recorded).list(GenerationId(f.generation), f.session)
                rows.map { it.photoId } shouldBe listOf(pending, approved, rejected, old)
                recorded.sql.size shouldBe 4
                recorded.sql.count { it.contains("FROM active_attendance_report_submissions") } shouldBe 1
                rows.forEach { row ->
                    row.members.map { it.membershipId } shouldBe f.members
                    row.members[0].priorReports shouldBe listOf(TeamPhotoReportView("LATE", true, null, f.now), TeamPhotoReportView("EARLY_LEAVE", true, "조퇴 사유", f.now), TeamPhotoReportView("ABSENT", false, null))
                    row.members[1].priorReports.last() shouldBe TeamPhotoReportView("ABSENT", true, "", f.now)
                    row.members[1].provisionalStatus shouldBe "LATE_ONE_HOUR"
                }
                rows.first().members[0].selected shouldBe false
                rows.first().members[0].provisionalStatus shouldBe "ABSENT"
                rows.map { it.members[1].userName } shouldBe rows.map { "스냅샷-${it.photoId}" }
                rows.last().members[0].selected shouldBe true
                rows.last().members[0].provisionalStatus shouldBe "UNDECIDED"
                pool.hikariPoolMXBean.activeConnections shouldBe 0
            }
        }
        then("사진 없음은 두 SQL이며 멤버 없는 사진은 보고 SQL을 생략하고 없는 세션·기수는 기존 오류다") {
            PhotoSinglePoolFixture(jdbc).use { f ->
                val recorded = PhotoRecordingDataSource(dataSource)
                val port = adapter(recorded)
                port.list(GenerationId(f.generation), f.session) shouldBe emptyList()
                recorded.sql.size shouldBe 2
                f.photo("REJECTED", true, f.now, emptyRoster = true)
                recorded.sql.clear()
                port.list(GenerationId(f.generation), f.session).single().members shouldBe emptyList()
                recorded.sql.size shouldBe 3
                recorded.sql.clear()
                shouldThrow<TeamPhotoNotFoundException> { port.list(GenerationId(f.generation + 1), f.session) }
                recorded.sql.size shouldBe 1
                shouldThrow<TeamPhotoNotFoundException> { port.list(GenerationId(f.generation), Long.MAX_VALUE) }
            }
        }
        then("세션·사진·멤버·보고 각 SQL 실패를 변환하고 연결 반환 후 정상 재조회한다") {
            PhotoSinglePoolFixture(jdbc).use { f ->
                f.photo("PENDING", true, f.now)
                val recorded = PhotoRecordingDataSource(dataSource)
                val port = adapter(recorded)
                listOf("FROM sessions", "FROM team_attendance_photos", "FROM team_attendance_photo_members", "FROM active_attendance_report_submissions").forEach { stage ->
                    recorded.failOn = stage
                    val error = shouldThrow<AttendancePersistenceException> { port.list(GenerationId(f.generation), f.session) }
                    error.message shouldBe "Attendance persistence operation failed."
                    (dataSource as HikariDataSource).hikariPoolMXBean.activeConnections shouldBe 0
                    recorded.failOn = null
                    port.list(GenerationId(f.generation), f.session).size shouldBe 1
                }
            }
        }
    }
})

private class PhotoRecordingDataSource(target: DataSource) : DelegatingDataSource(target) {
    val sql = mutableListOf<String>()
    var failOn: String? = null
    override fun getConnection(): Connection = record(super.getConnection())
    override fun getConnection(username: String, password: String): Connection = record(super.getConnection(username, password))
    private fun record(connection: Connection): Connection = Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
        if (method.name == "prepareStatement") {
            val query = args!![0] as String
            sql += query
            if (failOn?.let { query.contains(it) } == true) throw SQLException("합성 DB 오류", "42000")
        }
        try { method.invoke(connection, *(args ?: emptyArray())) } catch (error: InvocationTargetException) { throw error.targetException }
    } as Connection
}

private class PhotoSinglePoolFixture(private val jdbc: JdbcTemplate) : AutoCloseable {
    val now: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)
    private val marker = UUID.randomUUID().toString()
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'사진 단일 연결','2450-01-01','2450-06-30') RETURNING id", Long::class.java, 180000 + kotlin.math.abs(marker.hashCode() % 100000))!!
    private val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'사진 팀') RETURNING id", Long::class.java, generation)!!
    private val users = (0..1).map { index -> jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id", Long::class.java,
        "팀원$index", "+8210" + (10000000 + kotlin.math.abs((marker + index).hashCode() % 80000000)), "$marker-$index")!! }
    val members = users.map { user -> jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',?,now(),now()) RETURNING id", Long::class.java, user, generation, team)!! }
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'사진 세션','TEAM',?,?) RETURNING id", Long::class.java, generation, Timestamp.from(now.minusSeconds(100)), Timestamp.from(now.plusSeconds(100)))!!
    fun photo(status: String, selected: Boolean, submitted: Instant, emptyRoster: Boolean = false): Long {
        val key = UUID.randomUUID().toString()
        val photoTeam = if (status == "APPROVED") jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,?) RETURNING id", Long::class.java, generation, "승인 팀-$key")!! else team
        val upload = jdbc.queryForObject("INSERT INTO team_attendance_photo_uploads(generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at) VALUES (?,?,?,?,?,'image/png',1,'checksum',?) RETURNING id", Long::class.java, generation, session, photoTeam, members[0], key, Timestamp.from(now.plusSeconds(300)))!!
        val photo = jdbc.queryForObject("INSERT INTO team_attendance_photos(upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at,status) VALUES (?,?,?,?,?,?,'version','image/png',1,'checksum',?,?,?) RETURNING id", Long::class.java, upload, generation, session, photoTeam, members[0], key, Timestamp.from(now), Timestamp.from(submitted), status)!!
        if (!emptyRoster) members.forEachIndexed { index, member -> jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?,?,?)", photo, member, if(index == 0) null else "스냅샷-$photo", if(index == 0) selected else !selected) }
        return photo
    }
    fun report(index: Int, type: String, reason: String?, at: Instant) { jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,?,?,?)", generation, session, members[index], type, reason, Timestamp.from(at)) }
    override fun close() {
        listOf("team_attendance_photo_members").forEach { jdbc.update("DELETE FROM $it WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", session) }
        listOf("team_attendance_photos", "team_attendance_photo_uploads", "attendance_report_submissions", "attendance_records").forEach { jdbc.update("DELETE FROM $it WHERE session_id=?", session) }
        jdbc.update("DELETE FROM sessions WHERE id=?", session)
        jdbc.update("DELETE FROM memberships WHERE generation_id=?", generation)
        jdbc.update("DELETE FROM teams WHERE generation_id=?", generation)
        users.forEach { jdbc.update("DELETE FROM users WHERE id=?", it) }
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
}
