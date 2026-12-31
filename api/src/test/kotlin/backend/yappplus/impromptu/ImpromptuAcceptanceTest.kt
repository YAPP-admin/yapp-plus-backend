package backend.yappplus.impromptu

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import backend.yappplus.user.OidcProvider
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

private val NOW = Instant.parse("2026-12-31T15:00:00Z")
private const val CREATE = "/api/impromptus"
private const val PRESIGN = "$CREATE/thumbnail-images/presign"
private const val PHOTO = """{"contentType":"image/jpeg","sizeBytes":3,"checksumSha256":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}"""

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, ImpromptuTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class ImpromptuAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    users: UserPort,
    sessions: SessionPort,
    mapper: ObjectMapper,
    photos: ImpromptuTestPhotos,
) : BehaviorSpec({
    fun user(number: Int, approved: Boolean = true): Long {
        val user = users.create("번개 사용자 $number", "+82105570400$number",
            OidcIdentity(OidcProvider.GOOGLE, "impromptu-$number", null))
        if (approved) jdbc.update(
            "UPDATE members SET review_status='APPROVED', review_source='AUTOMATIC', role='PLAYER', reviewed_at=? WHERE user_id=?",
            NOW.atOffset(ZoneOffset.UTC), user.id,
        )
        return user.id
    }

    fun authorization(userId: Long) = "Bearer ${sessions.issue(userId, NOW).accessToken}"

    fun request(path: String, payload: String, authorization: String? = null) =
        post(path).contentType(MediaType.APPLICATION_JSON).content(payload).apply {
            if (authorization != null) header(HttpHeaders.AUTHORIZATION, authorization)
        }

    fun reserve(authorization: String): String {
        val response = mvc.perform(request(PRESIGN, PHOTO, authorization))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return mapper.readTree(response).path("reference").asText()
    }

    fun body(ref: String, capacity: Int = 30, startsTime: String? = null, deadlineTime: String = "23:59") =
        mapper.writeValueAsString(mapOf(
            "title" to "한강 러닝", "body" to "5km 달려요", "thumbnailReference" to ref,
            "startsDate" to "2027-01-01", "startsTime" to startsTime,
            "recruitmentDeadlineDate" to "2027-01-01", "recruitmentDeadlineTime" to deadlineTime,
            "capacity" to capacity, "openChatUrl" to "example.test/chat",
        ))

    given("COM-04·MEM-05 승인 미탈퇴 회원이 대표 사진을 예약했을 때") {
        then("미업로드와 타인 예약은 거절하고 업로드한 본인 사진으로 번개와 방장 참여를 저장한다") {
            val host = user(1)
            val hostAuth = authorization(host)
            val otherAuth = authorization(user(2))
            val ref = reserve(hostAuth)

            mvc.perform(request(CREATE, body(ref), hostAuth)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_PHOTO"))
            photos.uploaded.add(ref)
            mvc.perform(request(CREATE, body(ref), otherAuth)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_PHOTO"))

            val response = mvc.perform(request(CREATE, body(ref), hostAuth))
                .andExpect(status().isCreated).andReturn().response.contentAsString
            val id = mapper.readTree(response).path("id").asLong()
            jdbc.queryForObject("SELECT user_id FROM impromptu_participants WHERE impromptu_id=?", Long::class.java, id) shouldBe host
            val row = jdbc.queryForMap("SELECT starts_time, capacity, open_chat_url FROM impromptu WHERE id=?", id)
            row["starts_time"] shouldBe null
            row["capacity"] shouldBe 30
            row["open_chat_url"] shouldBe "example.test/chat"

            mvc.perform(request(CREATE, body(ref), hostAuth)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_PHOTO"))
        }

        then("정원 초과와 현재·시작 이후 마감을 거절하고 시작과 같은 마감을 허용한다") {
            val auth = authorization(user(3))
            val ref = reserve(auth)
            photos.uploaded.add(ref)
            val invalidPayloads = listOf(
                body(ref, 1), body(ref, 31), body(ref, deadlineTime = "00:00"), body(ref, startsTime = "23:58"),
            )
            for (payload in invalidPayloads) {
                mvc.perform(request(CREATE, payload, auth)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_REQUEST"))
            }
            mvc.perform(request(CREATE, body(ref, 2, "23:59"), auth)).andExpect(status().isCreated)
        }

        then("방장 참여 저장에 실패하면 번개와 예약 소비를 함께 롤백한다") {
            val host = user(4)
            val auth = authorization(host)
            val ref = reserve(auth)
            photos.uploaded.add(ref)
            jdbc.execute("ALTER TABLE impromptu_participants ADD CONSTRAINT impromptu_test_host_failure CHECK (user_id <> $host)")
            try {
                mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isServiceUnavailable)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_UNAVAILABLE"))
                jdbc.queryForObject("SELECT count(*) FROM impromptu WHERE host_user_id=?", Long::class.java, host) shouldBe 0L
                jdbc.queryForObject("SELECT count(*) FROM impromptu_thumbnail_uploads WHERE reference=?", Long::class.java, ref) shouldBe 1L
            } finally {
                jdbc.execute("ALTER TABLE impromptu_participants DROP CONSTRAINT impromptu_test_host_failure")
            }
            mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
        }
    }

    given("COM-04 생성 권한이 없거나 공개 계약을 확인할 때") {
        then("미인증·승인 대기·탈퇴 사용자의 대표 사진 예약과 생성을 거절한다") {
            val pending = authorization(user(5, approved = false))
            val withdrawn = user(6)
            val previousAuth = authorization(withdrawn)
            jdbc.update(
                "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?",
                NOW.atOffset(ZoneOffset.UTC), withdrawn,
            )
            for ((path, payload) in listOf(PRESIGN to PHOTO, CREATE to body("missing"))) {
                mvc.perform(request(path, payload)).andExpect(status().isUnauthorized)
                mvc.perform(request(path, payload, pending)).andExpect(status().isForbidden)
                mvc.perform(request(path, payload, previousAuth)).andExpect(status().isUnauthorized)
            }
        }

        then("생성 및 사진 예약 API의 인증과 응답, 정원 범위를 OpenAPI로 제공한다") {
            val document = mapper.readTree(mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val capacity = document.at("/components/schemas/CreateImpromptuRequest/properties/capacity")
            capacity.path("minimum").asInt() shouldBe 2
            capacity.path("maximum").asInt() shouldBe 30
            for ((path, success) in listOf(CREATE to "201", PRESIGN to "200")) {
                val operation = document.path("paths").path(path).path("post")
                operation.path("security").any { it.has("userBearerAuth") } shouldBe true
                for (code in listOf(success, "400", "401", "403", "415", "503")) {
                    operation.path("responses").has(code) shouldBe true
                }
            }
        }
    }
})

internal class ImpromptuTestPhotos : GatheringPhotoUploadPort {
    val uploaded = ConcurrentHashMap.newKeySet<String>()

    override fun signUpload(reservation: GatheringPhotoReservation, ttl: Duration) =
        GatheringPhotoUpload(reservation.reference, "https://photos.test/upload",
            emptyMap(), NOW.plus(ttl), reservation.expiresAt)

    override fun verifyUpload(reservation: GatheringPhotoReservation) {
        if (reservation.reference !in uploaded) throw InvalidGatheringPhotoUploadException()
    }
}

@TestConfiguration(proxyBeanMethods = false)
internal class ImpromptuTestConfiguration {
    @Bean @Primary
    fun impromptuTestClock() = Clock.fixed(NOW, ZoneOffset.UTC)

    @Bean @Primary
    fun impromptuTestPhotos() = ImpromptuTestPhotos()
}
