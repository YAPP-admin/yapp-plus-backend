package backend.yappplus.attendance

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.*
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=1000",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, AdminTeamPhotoListStorageConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminTeamPhotoListAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc, private val jdbc: JdbcTemplate, private val staffAuth: StaffAuthenticationService,
    private val storage: AdminTeamPhotoListStorage, private val environment: Environment, private val mapper: ObjectMapper,
) : BehaviorSpec({
    given("실제 공통 OSIV 설정과 외부 트랜잭션 없는 단일 연결 풀") {
        then("인증된 GET은 사진·보고를 반환하고 DB 연결 반납 뒤 URL을 발급하며 저장소 실패 후 재요청한다") {
            environment.getProperty("spring.datasource.hikari.maximum-pool-size", Int::class.java) shouldBe 1
            environment.getProperty("spring.jpa.open-in-view", Boolean::class.java) shouldBe false
            TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
            // Fixture statements are committed independently; the HTTP request has no surrounding test transaction.
            val f = photoQueryFixture(jdbc)
            val login = "photo-http-${UUID.randomUUID()}"
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, login)!!
            try {
                val token = staffAuth.login(StaffLoginCommand(login, "test-password")).accessToken
                val path = "/api/admin/generations/${f.generation}/sessions/${f.session}/team-attendance-photos"
                storage.calls = 0; storage.fail = false
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
                storage.calls shouldBe 0
                val first = f.photo()
                jdbc.update("UPDATE team_attendance_photos SET status='REJECTED' WHERE id=?", first)
                val second = f.photo()
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,'LATE','늦어요',?)", f.generation, f.session, f.members[0], Timestamp.from(Instant.now()))
                val response = mvc.perform(get(path).header("Authorization", "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].photoId").value(second))
                    .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                    .andExpect(jsonPath("$.items[0].members[0].provisionalStatus").value("PRESENT"))
                    .andExpect(jsonPath("$.items[0].members[1].provisionalStatus").value("ABSENT"))
                    .andExpect(jsonPath("$.items[0].members[0].priorReports[0].reported").value(true))
                    .andExpect(jsonPath("$.items[0].members[0].priorReports[0].reason").value("늦어요"))
                    .andExpect(jsonPath("$.items[0].readUrl").value("https://photo.example.test/version-1"))
                    .andReturn().response.contentAsString
                mapper.readTree(response).path("items").size() shouldBe 2
                storage.calls shouldBe 2
                mvc.perform(get(path)).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                mvc.perform(get(path).header("Authorization", "Bearer ${f.tokens[0]}"))
                    .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
                mvc.perform(get("/api/admin/generations/${f.generation + 1}/sessions/${f.session}/team-attendance-photos").header("Authorization", "Bearer $token"))
                    .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("TEAM_PHOTO_NOT_FOUND"))
                mvc.perform(get("/api/admin/generations/${f.generation}/sessions/${Long.MAX_VALUE}/team-attendance-photos").header("Authorization", "Bearer $token"))
                    .andExpect(status().isNotFound)
                storage.fail = true
                mvc.perform(get(path).header("Authorization", "Bearer $token"))
                    .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("TEAM_PHOTO_STORAGE_FAILED"))
                storage.fail = false
                // A real missing relation exercises adapter error translation, not an application mock.
                jdbc.execute("ALTER VIEW active_attendance_report_submissions RENAME TO photo_list_reports_temporarily_hidden")
                try {
                    mvc.perform(get(path).header("Authorization", "Bearer $token"))
                        .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("ATTENDANCE_UNAVAILABLE"))
                        .andExpect(jsonPath("$.message").value("Attendance persistence operation failed."))
                } finally { jdbc.execute("ALTER VIEW photo_list_reports_temporarily_hidden RENAME TO active_attendance_report_submissions") }
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk)
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at=clock_timestamp()-INTERVAL '7 months' WHERE session_id=?", f.session)
                val before = storage.calls
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk).andExpect(jsonPath("$.items[0].readUrl").value(null as Any?))
                storage.calls shouldBe before
            } finally {
                storage.fail = false
                jdbc.update("DELETE FROM team_attendance_photo_members WHERE photo_id IN (SELECT id FROM team_attendance_photos WHERE session_id=?)", f.session)
                listOf("team_attendance_photos", "team_attendance_photo_uploads", "attendance_report_submissions").forEach { jdbc.update("DELETE FROM $it WHERE session_id=?", f.session) }
                jdbc.update("DELETE FROM sessions WHERE id=?", f.session)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id IN (SELECT user_id FROM memberships WHERE generation_id=?)", f.generation)
                jdbc.update("DELETE FROM memberships WHERE generation_id=?", f.generation)
                jdbc.update("DELETE FROM teams WHERE generation_id=?", f.generation)
                f.users.forEach { jdbc.update("DELETE FROM members WHERE user_id=?", it); jdbc.update("DELETE FROM users WHERE id=?", it) }
                jdbc.update("DELETE FROM generations WHERE id=?", f.generation)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AdminTeamPhotoListStorageConfiguration {
    @Bean @Primary fun adminTeamPhotoListStorage(jdbc: JdbcTemplate) = AdminTeamPhotoListStorage(jdbc)
}
internal class AdminTeamPhotoListStorage(private val jdbc: JdbcTemplate) : TeamPhotoStoragePort {
    var calls = 0
    var fail = false
    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String {
        TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
        // This borrows the sole pool connection; it fails if the DB mapper still holds it.
        jdbc.queryForObject("SELECT 1", Int::class.java) shouldBe 1
        check(ttl > Duration.ZERO && ttl <= Duration.ofMinutes(5))
        calls++
        if (fail) throw TeamPhotoStorageException()
        return "https://photo.example.test/$versionId"
    }
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl = error("사용하지 않음")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("사용하지 않음")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("사용하지 않음")
    override fun deleteAllVersions(imageKey: String) = error("사용하지 않음")
}
