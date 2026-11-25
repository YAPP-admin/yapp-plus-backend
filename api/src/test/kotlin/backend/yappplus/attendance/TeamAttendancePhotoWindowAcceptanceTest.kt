package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.attendance.application.TeamPhotoUploadUrl
import com.fasterxml.jackson.databind.json.JsonMapper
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
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Base64

private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private val checksum = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(png))

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, TeamPhotoWindowStorageConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class TeamAttendancePhotoWindowAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val txManager: PlatformTransactionManager,
) : BehaviorSpec({
    val mapper = JsonMapper.builder().build()
    fun isolated(test: (PhotoQueryFixture) -> Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        try {
            val fixture = photoQueryFixture(jdbc)
            fixture.users.forEach { user ->
                jdbc.update("UPDATE auth_sessions SET access_expires_at=clock_timestamp()+INTERVAL '2 hours', refresh_expires_at=clock_timestamp()+INTERVAL '4 hours' WHERE user_id=?", user)
            }
            test(fixture)
        } finally { tx.setRollbackOnly() }
    }
    fun presign(f: PhotoQueryFixture) = mvc.perform(post("/api/sessions/${f.session}/team-attendance-photos/presign")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[0]}")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""{"filename":"team.png","contentType":"image/png","sizeBytes":8,"checksumSha256":"$checksum"}"""))
    fun submit(f: PhotoQueryFixture, key: String) = mvc.perform(post("/api/sessions/${f.session}/team-attendance-photos")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[0]}")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""{"imageKey":"$key","selectedMembershipIds":[${f.members[0]}]}"""))

    given("인증된 TEAM PLAYER가 공개 사진 POST를 호출할 때") {
        then("시작 10분 전에도 URL을 발급하고 사진을 최종 제출하여 공통 출석 시각을 남긴다") {
            isolated { f ->
                jdbc.update("UPDATE sessions SET starts_at=clock_timestamp()+INTERVAL '10 minutes', ends_at=clock_timestamp()+INTERVAL '70 minutes' WHERE id=?", f.session)
                val presignResult = presign(f).andExpect(status().isOk).andReturn()
                val key = mapper.readTree(presignResult.response.contentAsString).path("imageKey").asText()
                val submitted = submit(f, key).andExpect(status().isCreated)
                    .andExpect(jsonPath("$.status").value("PENDING")).andReturn()
                val responseTime = Instant.parse(mapper.readTree(submitted.response.contentAsString).path("submittedAt").asText())
                val startsAt = jdbc.queryForObject("SELECT starts_at FROM sessions WHERE id=?", Timestamp::class.java, f.session)!!.toInstant()
                check(responseTime.isBefore(startsAt))
                jdbc.queryForObject("SELECT submitted_at FROM team_attendance_photos WHERE session_id=?", Timestamp::class.java, f.session)!!.toInstant() shouldBe responseTime
            }
        }
        then("시작 20분 전보다 이르면 기존 409를 반환한다") {
            isolated { f ->
                jdbc.update("UPDATE sessions SET starts_at=clock_timestamp()+INTERVAL '30 minutes', ends_at=clock_timestamp()+INTERVAL '90 minutes' WHERE id=?", f.session)
                presign(f).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("TEAM_PHOTO_UNAVAILABLE"))
            }
        }
        then("URL을 먼저 발급받아도 최종 제출 시 종료되면 기존 409를 반환하고 예약을 유지한다") {
            isolated { f ->
                jdbc.update("UPDATE sessions SET starts_at=clock_timestamp()+INTERVAL '10 minutes', ends_at=clock_timestamp()+INTERVAL '70 minutes' WHERE id=?", f.session)
                val key = mapper.readTree(presign(f).andExpect(status().isOk).andReturn().response.contentAsString).path("imageKey").asText()
                jdbc.update("UPDATE sessions SET starts_at=clock_timestamp()-INTERVAL '70 minutes', ends_at=clock_timestamp()-INTERVAL '10 minutes' WHERE id=?", f.session)
                submit(f, key).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("TEAM_PHOTO_UNAVAILABLE"))
                jdbc.queryForObject("SELECT submitted_at FROM team_attendance_photo_uploads WHERE image_key=?", Timestamp::class.java, key) shouldBe null
            }
        }
        then("미인증 사용자는 예약과 제출을 시작할 수 없다") {
            mvc.perform(post("/api/sessions/1/team-attendance-photos/presign")).andExpect(status().isUnauthorized)
            mvc.perform(post("/api/sessions/1/team-attendance-photos")).andExpect(status().isUnauthorized)
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class TeamPhotoWindowStorageConfiguration {
    @Bean @Primary fun teamPhotoWindowStorage(): TeamPhotoStoragePort = object : TeamPhotoStoragePort {
        override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl =
            TeamPhotoUploadUrl(imageKey, "https://upload.example.test/$imageKey", emptyMap(), Instant.now().plus(ttl))
        override fun inspect(imageKey: String): TeamPhotoInspect = TeamPhotoInspect("image/png", png.size.toLong(), checksum, "version-1", Instant.now())
        override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = png
        override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String = "https://photo.example.test/$versionId"
        override fun deleteAllVersions(imageKey: String) = Unit
    }
}
