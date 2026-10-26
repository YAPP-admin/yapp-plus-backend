package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.attendance.application.AttendanceHistoryService
import backend.yappplus.attendance.application.AttendanceHistoryQueryPort
import backend.yappplus.attendance.application.TeamAttendanceDecisionStatus
import backend.yappplus.attendance.application.InvalidAttendanceHistoryCursorException
import backend.yappplus.user.UserId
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
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(classes = [AttendanceHistoryTestApp::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AttendanceHistoryQueryAdapterIntegrationTest @Autowired constructor(
    private val port: AttendanceHistoryQueryPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-26T05:00:00Z")
    val service = AttendanceHistoryService(port, Clock.fixed(now, ZoneOffset.UTC))

    given("현재 기수 PLAYER와 시작 전후 세션 및 과거 지각 시각을 가진 수동 PRESENT") {
        val generation = jdbc.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (984, '이력테스트', '2026-10-01', '2026-11-30') RETURNING id",
            Long::class.java,
        )!!
        val user = jdbc.queryForObject(
            "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('이력회원', ?, 'APPLE', ?) RETURNING id",
            Long::class.java, "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString(),
        )!!
        val member = jdbc.queryForObject(
            "INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', now(), now()) RETURNING id",
            Long::class.java, user, generation,
        )!!
        val regular = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '정기 세션', 'REGULAR', ?, ?, '장소') RETURNING id",
            Long::class.java, generation, Timestamp.from(now.minusSeconds(7200)), Timestamp.from(now.plusSeconds(7200)),
        )!!
        val team = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at) VALUES (?, '팀 세션', 'TEAM', ?, ?) RETURNING id",
            Long::class.java, generation, Timestamp.from(now), Timestamp.from(now.plusSeconds(7200)),
        )!!
        jdbc.update(
            "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, '미래 세션', 'REGULAR', ?, ?, '장소')",
            generation, Timestamp.from(now.plusSeconds(86400)), Timestamp.from(now.plusSeconds(90000)),
        )
        jdbc.update(
            "INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, staff_override_status, checked_in_at, early_leave_at, verification_method) VALUES (?, ?, ?, 'PRESENT', 'PRESENT', ?, ?, 'STAFF')",
            generation, regular, member, Timestamp.from(now.minusSeconds(3600)), Timestamp.from(now.plusSeconds(3600)),
        )

        `when`("본인 이력을 조회하면") {
            val result = service.find(UserId(user), null)
            then("시작한 세션만 최신순으로 보여 주고 수동 PRESENT의 남은 지각과 조퇴 시각을 표시한다") {
                result.summary.totalSessionCount shouldBe 3
                result.summary.startedSessionCount shouldBe 2
                result.items.map { it.sessionId } shouldBe listOf(team, regular)
                result.items.first().staffDecisionStatus shouldBe TeamAttendanceDecisionStatus.NOT_SUBMITTED
                result.items.last().attendanceStatus shouldBe AttendanceDisplayStatus.LATE_AND_EARLY_LEAVE
                result.nextCursor shouldBe null

                val teamId = jdbc.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '이력 팀') RETURNING id", Long::class.java, generation)!!
                jdbc.update("UPDATE memberships SET team_id = ? WHERE id = ?", teamId, member)
                val imageKey = "attendance/team/${UUID.randomUUID()}"
                val uploadId = jdbc.queryForObject(
                    "INSERT INTO team_attendance_photo_uploads(generation_id, session_id, team_id, uploader_membership_id, image_key, content_type, size_bytes, checksum_sha256, expires_at) VALUES (?, ?, ?, ?, ?, 'image/png', 100, 'checksum', ?) RETURNING id",
                    Long::class.java, generation, team, teamId, member, imageKey, Timestamp.from(now.plusSeconds(900)),
                )!!
                val photoId = jdbc.queryForObject(
                    "INSERT INTO team_attendance_photos(upload_id, generation_id, session_id, team_id, uploader_membership_id, image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at, status) VALUES (?, ?, ?, ?, ?, ?, 'v1', 'image/png', 100, 'checksum', ?, ?, 'PENDING') RETURNING id",
                    Long::class.java, uploadId, generation, team, teamId, member, imageKey, Timestamp.from(now), Timestamp.from(now),
                )!!
                jdbc.update("INSERT INTO team_attendance_photo_members(photo_id, membership_id, user_name, selected) VALUES (?, ?, '이력회원', false)", photoId, member)
                service.find(UserId(user), null).items.first().staffDecisionStatus shouldBe TeamAttendanceDecisionStatus.NOT_SELECTED
                jdbc.update("UPDATE team_attendance_photo_members SET selected = true WHERE photo_id = ? AND membership_id = ?", photoId, member)
                service.find(UserId(user), null).items.first().staffDecisionStatus shouldBe TeamAttendanceDecisionStatus.PENDING
                jdbc.update("UPDATE team_attendance_photos SET status = 'APPROVED', deleted_at = clock_timestamp() WHERE id = ?", photoId)
                service.find(UserId(user), null).items.first().staffDecisionStatus shouldBe TeamAttendanceDecisionStatus.APPROVED

                (1..20).forEach { index ->
                    jdbc.update(
                        "INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name) VALUES (?, ?, 'REGULAR', ?, ?, '장소')",
                        generation, "추가 세션$index", Timestamp.from(now.minusSeconds(index.toLong())), Timestamp.from(now.plusSeconds(3600)),
                    )
                }
                val firstPage = service.find(UserId(user), null)
                firstPage.items.size shouldBe 20
                (firstPage.nextCursor != null) shouldBe true
                val secondPage = service.find(UserId(user), firstPage.nextCursor)
                secondPage.items.size shouldBe 2
                secondPage.nextCursor shouldBe null
                (firstPage.items.map { it.sessionId }.toSet() intersect secondPage.items.map { it.sessionId }.toSet()) shouldBe emptySet()
                shouldThrow<InvalidAttendanceHistoryCursorException> { service.find(UserId(user + 1000), firstPage.nextCursor) }

                val noGeneration = AttendanceHistoryService(port, Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC))
                noGeneration.find(UserId(user), null).summary shouldBe backend.yappplus.attendance.application.AttendanceHistorySummary(0, 0)
            }
        }

        `when`("현재 기수의 PLAYER가 아닌 계정으로 조회하면") {
            val otherUser = jdbc.queryForObject(
                "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('다른회원', ?, 'APPLE', ?) RETURNING id",
                Long::class.java, "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}", UUID.randomUUID().toString(),
            )!!
            val result = service.find(UserId(otherUser), null)
            then("이력과 요약을 모두 비운다") {
                result.summary.totalSessionCount shouldBe 0
                result.summary.startedSessionCount shouldBe 0
                result.items shouldBe emptyList()
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceHistoryQueryAdapter::class)
internal class AttendanceHistoryTestApp {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
