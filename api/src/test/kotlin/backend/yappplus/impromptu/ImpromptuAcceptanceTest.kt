package backend.yappplus.impromptu

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    staff: StaffAuthenticationService,
    mapper: ObjectMapper,
    photos: ImpromptuTestPhotos,
    transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    val participationFixtures = mutableListOf<Long>()

    afterEach {
        // These fixtures are also visible to the list endpoint while recruitment is open.
        participationFixtures.forEach { id ->
            jdbc.update("UPDATE impromptu SET deleted_at = ? WHERE id = ?", NOW.atOffset(ZoneOffset.UTC), id)
        }
        participationFixtures.clear()
    }

    fun user(number: Int, approved: Boolean = true): Long {
        val user = users.create("번개 사용자 $number", "+82105570${4000 + number}",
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

    fun body(
        ref: String, capacity: Int = 30, startsTime: String? = null, deadlineTime: String = "23:59",
        title: String = "한강 러닝", link: String? = "example.test/chat",
    ) =
        mapper.writeValueAsString(mapOf(
            "title" to title, "body" to "5km 달려요", "thumbnailReference" to ref,
            "startsDate" to "2027-01-01", "startsTime" to startsTime,
            "recruitmentDeadlineDate" to "2027-01-01", "recruitmentDeadlineTime" to deadlineTime,
            "capacity" to capacity, "openChatUrl" to link,
        ))

    fun edit(id: Long, payload: String, auth: String? = null) =
        put("$CREATE/$id").contentType(MediaType.APPLICATION_JSON).content(payload).apply {
            if (auth != null) header(HttpHeaders.AUTHORIZATION, auth)
        }

    given("COM-04·MEM-05·ADM-01 운영진이 번개 목록을 조회할 때") {
        then("세 탭의 일정·숨김 경계와 동일 시각을 포함한 커서 순서를 적용한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { transaction ->
                transaction.setRollbackOnly()
                val login = "admin-impromptu-list"
                jdbc.update("INSERT INTO staff (login_id, password_hash) VALUES (?, ?)", login, STAFF_TEST_PASSWORD_HASH)
                val token = "Bearer ${staff.login(StaffLoginCommand(login, "test-password")).accessToken}"
                val host = user(91)
                val cancelledUser = user(92)
                val withdrawnHost = user(93)
                val now = NOW.atOffset(ZoneOffset.UTC)
                val created = now.minusDays(2)
                fun fixture(
                    title: String, date: String, time: String? = null,
                    deadline: OffsetDateTime = now.minusHours(1), hostId: Long = host,
                ) =
                    requireNotNull(jdbc.queryForObject(
                        """
                        INSERT INTO impromptu
                            (host_user_id, title, body, thumbnail_reference, capacity, starts_date, starts_time,
                             recruitment_deadline_at, created_at, updated_at)
                        VALUES (?, ?, '번개 소개', ?, 2, ?, CAST(? AS time), ?, ?, ?) RETURNING id
                        """.trimIndent(),
                        Long::class.java, hostId, title, "impromptu/thumbnails/admin-list-$title", LocalDate.parse(date),
                        time, deadline, created, created,
                    ))
                val firstTie = fixture("동률 첫째", "2099-01-01", "00:00", hostId = withdrawnHost)
                val secondTie = fixture("동률 둘째", "2099-01-01", "00:00", now.plusHours(1))
                val unknownTime = fixture("시간 미정", "2099-01-01")
                val boundary = fixture("시작 시각 경계", "2027-01-01", "00:00")
                val midnight = fixture("다음 날 자정 경계", "2026-12-31")
                val hidden = fixture("숨김", "2026-12-31")
                val deletedHidden = fixture("삭제된 숨김", "2027-01-02")
                jdbc.update("UPDATE impromptu SET host_ineligible_at=? WHERE id=?", now, firstTie)
                jdbc.update(
                    "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=?, updated_at=? WHERE id=?",
                    now, now, withdrawnHost,
                )
                jdbc.update(
                    "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?), (?, ?, ?)",
                    firstTie, withdrawnHost, created, firstTie, host, created,
                )
                jdbc.update(
                    "UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id IN (?,?)",
                    now, hidden, deletedHidden,
                )
                jdbc.update("UPDATE impromptu SET deleted_at=? WHERE id=?", now, deletedHidden)
                jdbc.update(
                    "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at, cancelled_at) VALUES (?, ?, ?, NULL), (?, ?, ?, ?)",
                    secondTie, host, created, secondTie, cancelledUser, created, now,
                )
                val path = "/api/admin/impromptus"
                fun page(tab: String, size: Int = 100, cursor: String? = null) = mvc.perform(
                    get(path).header(HttpHeaders.AUTHORIZATION, token).param("tab", tab).param("size", "$size").apply {
                        cursor?.let { param("cursor", it) }
                    },
                )
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, authorization(host))).andExpect(status().isUnauthorized)
                val first = page("ONGOING", 1).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].id").value(secondTie))
                    .andExpect(jsonPath("$.items[0].host.id").value(host))
                    .andExpect(jsonPath("$.items[0].startsTime").value("00:00"))
                    .andExpect(jsonPath("$.items[0].participantCount").value(1))
                    .andExpect(jsonPath("$.items[0].status").value("RECRUITING"))
                    .andReturn().response.contentAsString
                val firstCursor = mapper.readTree(first).path("nextCursor").asText()
                val second = page("ONGOING", 1, firstCursor).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].id").value(firstTie))
                    .andExpect(jsonPath("$.items[0].host.id").value(withdrawnHost))
                    .andExpect(jsonPath("$.items[0].host.name").isEmpty)
                    .andExpect(jsonPath("$.items[0].participantCount").value(2))
                    .andExpect(jsonPath("$.items[0].status").value("CLOSED"))
                    .andReturn().response.contentAsString
                page("ONGOING", 1, mapper.readTree(second).path("nextCursor").asText())
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].id").value(unknownTime))
                    .andExpect(jsonPath("$.items[0].startsTime").isEmpty)
                page("PAST", cursor = firstCursor).andExpect(status().isBadRequest)
                page("HIDDEN", size = 0).andExpect(status().isBadRequest)
                fun ids(tab: String): List<Long> {
                    val items = mapper.readTree(
                        page(tab).andExpect(status().isOk).andReturn().response.contentAsString,
                    ).path("items")
                    return (0 until items.size()).map { items.path(it).path("id").asLong() }
                }
                val past = ids("PAST")
                (boundary in past && midnight in past && hidden !in past) shouldBe true
                val hiddenIds = ids("HIDDEN")
                (hidden in hiddenIds && deletedHidden !in hiddenIds) shouldBe true
            }
        }
    }

    given("COM-04·MEM-05 방장이 번개 모집을 수동 마감할 때") {
        then("예정 마감 직전의 요청을 저장하고 기존 참여와 예정 시각을 보존한다") {
            val auth = authorization(user(80))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val result = mvc.perform(request(CREATE, body(ref), auth))
                .andExpect(status().isCreated).andReturn().response.contentAsString
            val id = mapper.readTree(result).path("id").asLong()
            val at = NOW.atOffset(ZoneOffset.UTC)
            val deadline = at.plusNanos(1000)
            jdbc.update("UPDATE impromptu SET recruitment_deadline_at=? WHERE id=?", deadline, id)

            fun close() = mvc.perform(put("$CREATE/$id/recruitment/close").header(HttpHeaders.AUTHORIZATION, auth))
            close().andExpect(status().isNoContent)
            mvc.perform(get("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.recruitmentStatus").value("CLOSED"))
                .andExpect(jsonPath("$.recruitmentDeadlineAt").value(deadline.toInstant().toString()))
                .andExpect(jsonPath("$.manuallyClosedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.participantCount").value(1))

            val first = at.minusNanos(1000)
            jdbc.update(
                "UPDATE impromptu SET created_at=?, manually_closed_at=?, updated_at=? WHERE id=?",
                first.minusSeconds(1), first, first, id,
            )
            close().andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT manually_closed_at FROM impromptu WHERE id=?", OffsetDateTime::class.java, id) shouldBe first
            jdbc.queryForObject("SELECT updated_at FROM impromptu WHERE id=?", OffsetDateTime::class.java, id) shouldBe first
            mvc.perform(delete("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isNoContent)
        }

        then("미인증·비방장·미승인·숨김 요청과 예정 마감 정각의 요청을 거절한다") {
            val auth = authorization(user(81))
            val outsider = authorization(user(82))
            val pending = authorization(user(83, approved = false))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val result = mvc.perform(request(CREATE, body(ref), auth))
                .andExpect(status().isCreated).andReturn().response.contentAsString
            val id = mapper.readTree(result).path("id").asLong()
            val at = NOW.atOffset(ZoneOffset.UTC)

            fun close(token: String?, target: Long = id) = mvc.perform(put("$CREATE/$target/recruitment/close").apply {
                if (token != null) header(HttpHeaders.AUTHORIZATION, token)
            })

            close(null).andExpect(status().isUnauthorized)
            close(auth, 0).andExpect(status().isBadRequest)
            close(outsider).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_HOST_REQUIRED"))
            close(pending).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            jdbc.update("UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id=?", at, id)
            close(auth).andExpect(status().isNotFound)

            jdbc.update(
                """UPDATE impromptu SET admin_hidden_at=NULL, admin_hidden_reason=NULL, created_at=?,
                   recruitment_deadline_at=? WHERE id=?""",
                at.minusSeconds(60), at, id,
            )
            close(auth).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_RECRUITMENT_CLOSED"))
            jdbc.queryForObject("SELECT manually_closed_at FROM impromptu WHERE id=?", OffsetDateTime::class.java, id) shouldBe null
            mvc.perform(delete("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isNoContent)
        }

        then("OpenAPI에 요청 본문 없는 마감 계약과 상세의 수동 마감 시각을 제공한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andReturn().response.contentAsString
            val doc = mapper.readTree(response)
            val operation = doc.path("paths").path("$CREATE/{impromptuId}/recruitment/close").path("put")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.has("requestBody") shouldBe false
            operation.path("responses").path("204").path("content").isEmpty shouldBe true
            for (code in listOf("204", "400", "401", "403", "404", "409", "503")) {
                operation.path("responses").has(code) shouldBe true
            }
            doc.path("components").path("schemas").path("ImpromptuDetailResponse")
                .path("properties").has("manuallyClosedAt") shouldBe true
        }
    }

    given("COM-04·MEM-05 마감된 번개의 방장이 추가 모집을 요청할 때") {
        then("자동·어드민 마감을 다시 열고 정원보다 많은 기존 참여자를 유지한다") {
            val host = user(71)
            val guest = user(72)
            val otherGuest = user(73)
            val pending = user(74, approved = false)
            val outsider = user(75)
            val hostAuth = authorization(host)
            val now = NOW.atOffset(ZoneOffset.UTC)
            val createdAt = now.minusDays(1)
            val staff = jdbc.queryForObject(
                "INSERT INTO staff(login_id, password_hash) VALUES ('reopen-acceptance', crypt('test-only', gen_salt('bf', 12))) RETURNING id",
                Long::class.java,
            )!!
            val fixtures = mutableListOf<Long>()

            fun fixture(name: String, startsTime: LocalTime? = null, closesAt: OffsetDateTime = now): Long {
                val id = jdbc.queryForObject(
                    """
                    INSERT INTO impromptu
                        (host_user_id, title, body, thumbnail_reference, capacity, starts_date, starts_time,
                         recruitment_deadline_at, created_at, updated_at)
                    VALUES (?, ?, '소개', ?, 3, ?, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, host, name, "impromptu/thumbnails/reopen-$name",
                    LocalDate.parse("2027-01-01"), startsTime, closesAt, createdAt, createdAt,
                )!!
                fixtures += id
                listOf(host, guest, otherGuest).forEach {
                    jdbc.update(
                        "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
                        id, it, createdAt,
                    )
                }
                return id
            }

            fun reopen(
                id: Any,
                auth: String? = hostAuth,
                date: String = "2027-01-01",
                time: String = "01:00",
                capacity: String = "2",
            ) = mvc.perform(put("$CREATE/$id/recruitment/reopen")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"recruitmentDeadlineDate":"$date","recruitmentDeadlineTime":"$time","capacity":$capacity}""")
                .apply { if (auth != null) header(HttpHeaders.AUTHORIZATION, auth) })

            try {
                val automatic = fixture("자동 마감")
                reopen(automatic, null).andExpect(status().isUnauthorized)
                reopen(automatic, authorization(pending)).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
                reopen(automatic, authorization(guest)).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_HOST_REQUIRED"))
                reopen(0).andExpect(status().isBadRequest)
                reopen(Long.MAX_VALUE).andExpect(status().isNotFound)
                reopen(automatic, time = "00:00").andExpect(status().isBadRequest)
                reopen(automatic, date = "2027-01-02", time = "00:00").andExpect(status().isBadRequest)
                reopen(automatic, capacity = "2.5").andExpect(status().isBadRequest)
                reopen(automatic, capacity = "31").andExpect(status().isBadRequest)
                fun join(actor: Long) = mvc.perform(post("$CREATE/$automatic/participants")
                    .header(HttpHeaders.AUTHORIZATION, authorization(actor)))
                join(outsider).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_RECRUITMENT_CLOSED"))
                reopen(automatic).andExpect(status().isNoContent)
                reopen(automatic, time = "02:00", capacity = "30").andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_REOPEN_CONFLICT"))
                mvc.perform(get("$CREATE/$automatic").header(HttpHeaders.AUTHORIZATION, hostAuth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.recruitmentStatus").value("RECRUITING"))
                    .andExpect(jsonPath("$.capacity").value(2))
                    .andExpect(jsonPath("$.participantCount").value(3))
                jdbc.queryForObject(
                    "SELECT recruitment_deadline_at FROM impromptu WHERE id=?",
                    OffsetDateTime::class.java, automatic,
                )?.toInstant() shouldBe NOW.plusSeconds(3600)
                mvc.perform(get("/api/gatherings").param("filter", "IMPROMPTU").header(HttpHeaders.AUTHORIZATION, hostAuth))
                    .andExpect(status().isOk).andReturn().response.contentAsString.let { response ->
                        mapper.readTree(response).path("items").first { it.path("id").asLong() == automatic }
                            .path("recruitmentStatus").asText() shouldBe "RECRUITING"
                    }
                mvc.perform(delete("$CREATE/$automatic/participants/me")
                    .header(HttpHeaders.AUTHORIZATION, authorization(guest))).andExpect(status().isNoContent)
                join(guest).andExpect(status().isNoContent)
                mvc.perform(put("$CREATE/$automatic/recruitment/close").header(HttpHeaders.AUTHORIZATION, hostAuth))
                    .andExpect(status().isNoContent)
                mvc.perform(get("$CREATE/$automatic").header(HttpHeaders.AUTHORIZATION, hostAuth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.recruitmentStatus").value("CLOSED"))
                    .andExpect(jsonPath("$.manuallyClosedAt").isNotEmpty)
                reopen(automatic, time = "02:00").andExpect(status().isNoContent)
                mvc.perform(get("$CREATE/$automatic").header(HttpHeaders.AUTHORIZATION, hostAuth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.recruitmentStatus").value("RECRUITING"))
                    .andExpect(jsonPath("$.manuallyClosedAt").doesNotExist())

                val manual = fixture("어드민 마감", LocalTime.of(1, 0), now.plusMinutes(30))
                jdbc.update("UPDATE impromptu SET manually_closed_at = ?, closed_by_staff_id = ? WHERE id = ?", now, staff, manual)
                reopen(manual, time = "01:01").andExpect(status().isBadRequest)
                reopen(manual).andExpect(status().isNoContent)
                jdbc.queryForObject(
                    "SELECT manually_closed_at IS NULL AND closed_by_staff_id IS NULL FROM impromptu WHERE id=?",
                    Boolean::class.java, manual,
                ) shouldBe true

                val racing = fixture("동시 요청")
                val results = Executors.newFixedThreadPool(2).use { executor ->
                    executor.invokeAll(listOf(
                        Callable { reopen(racing, capacity = "4").andReturn().response.status },
                        Callable { reopen(racing, capacity = "5").andReturn().response.status },
                    ), 5, TimeUnit.SECONDS).map { it.get() }
                }
                results.sorted() shouldBe listOf(204, 409)
                jdbc.queryForObject("SELECT capacity FROM impromptu WHERE id=?", Int::class.java, racing) shouldBe
                    if (results.first() == 204) 4 else 5

                val started = fixture("시작 정각", LocalTime.MIDNIGHT)
                reopen(started).andExpect(status().isConflict)
                val hidden = fixture("숨김")
                jdbc.update("UPDATE impromptu SET admin_hidden_at = ?, admin_hidden_reason = '숨김' WHERE id = ?", now, hidden)
                reopen(hidden).andExpect(status().isNotFound)
            } finally {
                fixtures.forEach {
                    jdbc.update("DELETE FROM impromptu_participants WHERE impromptu_id=?", it)
                    jdbc.update("DELETE FROM impromptu WHERE id=?", it)
                }
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }

        then("OpenAPI에 추가 모집 요청과 응답 계약을 제공한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andReturn().response.contentAsString
            val document = mapper.readTree(response)
            val operation = document.path("paths").path("$CREATE/{impromptuId}/recruitment/reopen").path("put")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.path("requestBody").path("required").asBoolean() shouldBe true
            val request = document.path("components").path("schemas").path("ReopenImpromptuRecruitmentRequest")
            request.path("properties").path("capacity").path("type").asText() shouldBe "integer"
            operation.path("responses").path("204").path("content").isEmpty shouldBe true
            for (code in listOf("204", "400", "401", "403", "404", "409", "415", "503")) {
                operation.path("responses").has(code) shouldBe true
            }
        }
    }

    given("COM-04·MEM-05 회원이 앱에서 번개 참여를 요청할 때") {
        fun createForParticipation(auth: String): Long {
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val response = mvc.perform(request(CREATE, body(ref, capacity = 2), auth))
                .andExpect(status().isCreated).andReturn().response.contentAsString
            return mapper.readTree(response).path("id").asLong().also { participationFixtures.add(it) }
        }

        fun join(id: Any, auth: String? = null) = mvc.perform(
            post("$CREATE/$id/participants").apply {
                if (auth != null) header(HttpHeaders.AUTHORIZATION, auth)
            },
        )

        then("오늘 열리는 번개에도 정원을 넘어 참여할 수 있고 동시 중복 요청은 한 건만 저장한다") {
            val hostAuth = authorization(user(40))
            val id = createForParticipation(hostAuth)
            val first = user(41)
            val second = user(42)
            jdbc.update("UPDATE members SET role = 'OB' WHERE user_id = ?", second)
            join(id, authorization(first)).andExpect(status().isNoContent)
            val secondAuth = authorization(second)
            Executors.newFixedThreadPool(2).use { executor ->
                val attempts = List(2) {
                    executor.submit<Int> { join(id, secondAuth).andReturn().response.status }
                }
                attempts.map { it.get(10, TimeUnit.SECONDS) }.sorted() shouldBe listOf(204, 409)
            }
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM impromptu_participants WHERE impromptu_id = ? AND cancelled_at IS NULL",
                Int::class.java, id,
            ) shouldBe 3
            join(id, hostAuth).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_ALREADY_PARTICIPATING"))
            val yesterday = NOW.minusSeconds(86400).atOffset(ZoneOffset.UTC)
            jdbc.update(
                "UPDATE impromptu_participants SET joined_at = ?, cancelled_at = ? WHERE impromptu_id = ? AND user_id = ?",
                yesterday, yesterday, id, first,
            )
            join(id, authorization(first)).andExpect(status().isNoContent)
            jdbc.queryForObject(
                "SELECT joined_at FROM impromptu_participants WHERE impromptu_id = ? AND user_id = ? AND cancelled_at IS NULL",
                { row, _ -> row.getObject(1, OffsetDateTime::class.java).toInstant() }, id, first,
            ) shouldBe NOW
        }

        then("인증·승인 자격을 확인하고 비공개 번개와 마감 시각에 도달한 번개의 참여를 차단한다") {
            val host = user(43)
            val id = createForParticipation(authorization(host))
            val member = user(44)
            val auth = authorization(member)
            val withdrawn = user(46)
            val withdrawnAuth = authorization(withdrawn)
            val now = NOW.atOffset(ZoneOffset.UTC)
            jdbc.update("UPDATE users SET deleted_at = ? WHERE id = ?", now, withdrawn)
            join(id, withdrawnAuth).andExpect(status().isUnauthorized)
            join(id).andExpect(status().isUnauthorized)
            join(id, authorization(user(45, approved = false))).andExpect(status().isForbidden)
            join(0, auth).andExpect(status().isBadRequest)
            join(Long.MAX_VALUE, auth).andExpect(status().isNotFound)
            jdbc.update("UPDATE impromptu SET admin_hidden_at = ?, admin_hidden_reason = '숨김' WHERE id = ?", now, id)
            join(id, auth).andExpect(status().isNotFound)
            jdbc.update("UPDATE impromptu SET admin_hidden_at = NULL, admin_hidden_reason = NULL WHERE id = ?", id)
            mvc.perform(put("$CREATE/$id/recruitment/close")
                .header(HttpHeaders.AUTHORIZATION, authorization(host)))
                .andExpect(status().isNoContent)
            join(id, auth).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_RECRUITMENT_CLOSED"))
                .andExpect(jsonPath("$.message").value("모집이 마감됐어요"))
            jdbc.update(
                "UPDATE impromptu SET manually_closed_at = NULL, created_at = ?, recruitment_deadline_at = ? WHERE id = ?",
                now.minusSeconds(60), now, id,
            )
            join(id, auth).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_RECRUITMENT_CLOSED"))
            jdbc.update("UPDATE users SET deleted_at = ? WHERE id = ?", now, host)
            join(id, auth).andExpect(status().isNotFound)
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM impromptu_participants WHERE impromptu_id = ?", Int::class.java, id,
            ) shouldBe 1
        }

        then("참여 요청 본문 없이 인증과 성공·오류 응답을 OpenAPI에 제공한다") {
            val document = mapper.readTree(mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val operation = document.path("paths").path("$CREATE/{id}/participants").path("post")
            operation.has("requestBody") shouldBe false
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            for (code in listOf("204", "400", "401", "403", "404", "409", "503")) {
                operation.path("responses").has(code) shouldBe true
            }
        }
    }

    given("COM-04·ADM-01 운영진이 번개 상세를 볼 때") {
        then("개설자와 현재 참여자를 집계하고 숨김과 모집 상태를 별도로 반환한다") {
            val login = "admin-impromptu-detail"
            jdbc.update("INSERT INTO staff (login_id, password_hash) VALUES (?, ?)", login, STAFF_TEST_PASSWORD_HASH)
            val staffAuth = "Bearer ${staff.login(StaffLoginCommand(login, "test-password")).accessToken}"
            val host = user(171)
            val guest = user(172)
            val rejoined = user(173)
            val cancelled = user(174)
            val withdrawn = user(175)
            val now = NOW.atOffset(ZoneOffset.UTC)
            val created = now.minusMinutes(5)
            val id = requireNotNull(jdbc.queryForObject(
                """
                INSERT INTO impromptu
                    (host_user_id, title, body, thumbnail_reference, capacity, starts_date,
                     recruitment_deadline_at, created_at, updated_at)
                VALUES (?, '운영진 상세', '소개', 'impromptu/thumbnails/admin-detail', 2, DATE '2027-01-02', ?, ?, ?)
                RETURNING id
                """.trimIndent(),
                Long::class.java, host, now.plusHours(1), created, created,
            ))
            participationFixtures += id
            listOf(host, guest, rejoined, cancelled, withdrawn).forEachIndexed { index, userId ->
                jdbc.update(
                    """
                    INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at, cancelled_at)
                    VALUES (?, ?, ?, ?)
                    """.trimIndent(),
                    id, userId, created.plusSeconds(index + 1L), now.takeIf { userId == cancelled },
                )
            }
            jdbc.update("UPDATE users SET deleted_at = ?, name = NULL WHERE id = ?", now, withdrawn)
            for ((number, position) in listOf(90701 to "DESIGN", 90702 to "SERVER")) {
                val date = LocalDate.of(2097, 1, number - 90700)
                val generation = jdbc.queryForObject(
                    """
                    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
                    VALUES (?, '운영진 번개 상세', ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, number, date, date,
                )
                jdbc.update(
                    """
                    INSERT INTO memberships
                        (user_id, generation_id, joined_as, status, position, joined_at, status_changed_at)
                    VALUES (?, ?, 'PLAYER', 'PLAYER', ?, ?, ?)
                    """.trimIndent(),
                    host, generation, position, created, created,
                )
            }
            val path = "/api/admin/impromptus"
            fun detail(target: Any = id, token: String = staffAuth) =
                mvc.perform(get("$path/$target").header(HttpHeaders.AUTHORIZATION, token))

            mvc.perform(get("$path/$id")).andExpect(status().isUnauthorized)
            detail(token = authorization(guest)).andExpect(status().isUnauthorized)
            for (invalid in listOf("bad", 0, -1)) detail(invalid).andExpect(status().isBadRequest)
            detail(Long.MAX_VALUE).andExpect(status().isNotFound)

            detail().andExpect(status().isOk)
                .andExpect(jsonPath("$.title").value("운영진 상세"))
                .andExpect(jsonPath("$.body").value("소개"))
                .andExpect(jsonPath("$.status").value("RECRUITING"))
                .andExpect(jsonPath("$.participantCount").value(3))
                .andExpect(jsonPath("$.capacity").value(2))
                .andExpect(jsonPath("$.host.id").value(host))
                .andExpect(jsonPath("$.host.position").value("SERVER"))
                .andExpect(jsonPath("$.host.generation").value(90702))
                .andExpect(jsonPath("$.startsDate").value("2027-01-02"))
                .andExpect(jsonPath("$.startsTime").isEmpty)
                .andExpect(jsonPath("$.openChatUrl").value(""))
                .andExpect(jsonPath("$.participants.length()").value(3))
                .andExpect(jsonPath("$.participants[0].isHost").value(true))
                .andExpect(jsonPath("$.participants[0].joinedAt").value(created.toInstant().toString()))
                .andExpect(jsonPath("$.participants[1].name").value("번개 사용자 172"))
                .andExpect(jsonPath("$.participants[2].joinedAt").value(created.plusSeconds(3).toInstant().toString()))

            jdbc.update(
                """UPDATE impromptu SET admin_hidden_at = ?, admin_hidden_reason = '운영진 검토',
                    host_ineligible_at = ?, manually_closed_at = ? WHERE id = ?""",
                now, now, now, id,
            )
            jdbc.update("UPDATE users SET deleted_at = ?, name = NULL WHERE id = ?", now, host)
            detail().andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.adminHiddenAt").value(NOW.toString()))
                .andExpect(jsonPath("$.adminHiddenReason").value("운영진 검토"))
                .andExpect(jsonPath("$.hostIneligible").value(true))
                .andExpect(jsonPath("$.host.name").isEmpty)
                .andExpect(jsonPath("$.host.generation").isEmpty)
                .andExpect(jsonPath("$.participants[0].isHost").value(true))
                .andExpect(jsonPath("$.participants[0].name").isEmpty)
                .andExpect(jsonPath("$.participantCount").value(3))

            jdbc.update("UPDATE impromptu SET manually_closed_at = NULL, recruitment_deadline_at = ? WHERE id = ?", now, id)
            detail().andExpect(status().isOk).andExpect(jsonPath("$.status").value("CLOSED"))
            jdbc.update("UPDATE impromptu SET deleted_at = ? WHERE id = ?", now, id)
            detail().andExpect(status().isNotFound)
        }
    }

    given("COM-04·ADM-01 운영진이 번개의 공개 여부를 관리할 때") {
        then("최초 숨김 사유를 보존하고 공개 조건에 따라 앱 조회를 복구한다") {
            val login = "admin-impromptu-visibility"
            jdbc.update("INSERT INTO staff (login_id, password_hash) VALUES (?, ?)", login, STAFF_TEST_PASSWORD_HASH)
            val staffAuth = "Bearer ${staff.login(StaffLoginCommand(login, "test-password")).accessToken}"
            val host = user(68)
            val appAuth = authorization(host)
            val id = requireNotNull(jdbc.queryForObject(
                """
                INSERT INTO impromptu
                    (host_user_id, title, body, thumbnail_reference, capacity, starts_date,
                     recruitment_deadline_at, created_at, updated_at)
                VALUES (?, '숨김 테스트', '소개', 'impromptu/thumbnails/admin-hide', 2, ?, ?, ?, ?) RETURNING id
                """.trimIndent(),
                Long::class.java, host, LocalDate.parse("2027-01-02"), NOW.plusSeconds(3600).atOffset(ZoneOffset.UTC),
                NOW.minusSeconds(60).atOffset(ZoneOffset.UTC), NOW.minusSeconds(60).atOffset(ZoneOffset.UTC),
            ))
            jdbc.update(
                "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
                id, host, NOW.minusSeconds(60).atOffset(ZoneOffset.UTC),
            )
            val path = "/api/admin/impromptus/$id/hide"
            fun hide(payload: String, auth: String = staffAuth) =
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(payload))

            fun unhide() = mvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, staffAuth))

            fun detail() = mvc.perform(get("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, appAuth))

            fun listed(filter: String): Boolean {
                val response = mvc.perform(get("/api/gatherings").param("filter", filter)
                    .header(HttpHeaders.AUTHORIZATION, appAuth))
                    .andExpect(status().isOk).andReturn().response.contentAsString
                return mapper.readTree(response).path("items").any {
                    it.path("type").asString() == "IMPROMPTU" && it.path("id").asLong() == id
                }
            }

            try {
                detail().andExpect(status().isOk)
                listed("IMPROMPTU") shouldBe true
                listed("ALL") shouldBe true
                hide("""{"reason":"홍보·광고성 내용"}""", appAuth).andExpect(status().isUnauthorized)
                for (invalid in listOf("{}", """{"reason":42}""", """{"reason":"  "}""",
                    mapper.writeValueAsString(mapOf("reason" to "가".repeat(301))))) {
                    hide(invalid).andExpect(status().isBadRequest)
                }

                hide("""{"reason":" 홍보·광고성 내용 "}""").andExpect(status().isNoContent)
                val firstHiddenAt = jdbc.queryForObject(
                    "SELECT admin_hidden_at FROM impromptu WHERE id = ?", OffsetDateTime::class.java, id,
                )
                firstHiddenAt shouldBe NOW.atOffset(ZoneOffset.UTC)
                hide("""{"reason":"다른 사유"}""").andExpect(status().isNoContent)
                jdbc.queryForObject("SELECT admin_hidden_reason FROM impromptu WHERE id = ?", String::class.java, id) shouldBe "홍보·광고성 내용"
                jdbc.queryForObject("SELECT admin_hidden_at FROM impromptu WHERE id = ?", OffsetDateTime::class.java, id) shouldBe firstHiddenAt
                detail().andExpect(status().isNotFound)
                listed("ALL") shouldBe false
                listed("IMPROMPTU") shouldBe false
                mvc.perform(get("$CREATE/$id/thumbnail-image").header(HttpHeaders.AUTHORIZATION, appAuth))
                    .andExpect(status().isNotFound)
                mvc.perform(get("$CREATE/$id/participants").header(HttpHeaders.AUTHORIZATION, appAuth))
                    .andExpect(status().isNotFound)
                mvc.perform(post("$CREATE/$id/participants").header(HttpHeaders.AUTHORIZATION, appAuth))
                    .andExpect(status().isNotFound)
                mvc.perform(delete("$CREATE/$id/participants/me").header(HttpHeaders.AUTHORIZATION, appAuth))
                    .andExpect(status().isNotFound)

                unhide().andExpect(status().isNoContent)
                unhide().andExpect(status().isNoContent)
                detail().andExpect(status().isOk).andExpect(jsonPath("$.participantCount").value(1))

                val executor = Executors.newFixedThreadPool(2)
                try {
                    val requests = listOf("동시 사유 1", "동시 사유 2").map { reason ->
                        executor.submit<Int> {
                            hide(mapper.writeValueAsString(mapOf("reason" to reason))).andReturn().response.status
                        }
                    }
                    requests.map { it.get(10, TimeUnit.SECONDS) } shouldBe listOf(204, 204)
                    val firstReason = jdbc.queryForObject(
                        "SELECT admin_hidden_reason FROM impromptu WHERE id = ?", String::class.java, id,
                    )
                    (firstReason in listOf("동시 사유 1", "동시 사유 2")) shouldBe true
                    hide("""{"reason":"재시도"}""").andExpect(status().isNoContent)
                    jdbc.queryForObject("SELECT admin_hidden_reason FROM impromptu WHERE id = ?", String::class.java, id) shouldBe firstReason
                } finally {
                    executor.shutdownNow()
                }
                unhide().andExpect(status().isNoContent)

                jdbc.update("UPDATE impromptu SET host_ineligible_at = ? WHERE id = ?", NOW.atOffset(ZoneOffset.UTC), id)
                val custom = "가".repeat(300)
                hide(mapper.writeValueAsString(mapOf("reason" to custom))).andExpect(status().isNoContent)
                jdbc.queryForObject("SELECT admin_hidden_reason FROM impromptu WHERE id = ?", String::class.java, id) shouldBe custom
                unhide().andExpect(status().isNoContent)
                detail().andExpect(status().isNotFound)

                jdbc.update("UPDATE impromptu SET deleted_at = ? WHERE id = ?", NOW.atOffset(ZoneOffset.UTC), id)
                hide("""{"reason":"다른 사유"}""").andExpect(status().isNotFound)
                unhide().andExpect(status().isNotFound)
            } finally {
                jdbc.update("DELETE FROM impromptu_participants WHERE impromptu_id = ?", id)
                jdbc.update("DELETE FROM impromptu WHERE id = ?", id)
            }
        }
    }

    given("COM-04·MEM-05 승인 회원이 본인의 번개 참여를 취소할 때") {
        then("현재 참여만 취소하고 집계에 반영하며 권한 및 마감 조건을 적용한다") {
            val host = user(61)
            val guest = user(62)
            val outsider = user(63)
            val pending = user(64, approved = false)
            val now = NOW.atOffset(ZoneOffset.UTC)
            val joinedAt = now.minusHours(2)
            val fixtures = mutableListOf<Long>()

            fun fixture(name: String, schedule: String? = null, closesAt: OffsetDateTime = now.plusHours(1)): Long {
                val id = requireNotNull(jdbc.queryForObject(
                    """
                    INSERT INTO impromptu
                        (host_user_id, title, body, thumbnail_reference, capacity, starts_date, starts_time,
                         recruitment_deadline_at, created_at, updated_at)
                    VALUES (?, ?, '소개', ?, 2, ?, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, host, name, "impromptu/thumbnails/cancel-$name",
                    LocalDate.parse(if (schedule == null) "2027-01-02" else "2027-01-01"),
                    schedule?.let(LocalTime::parse), closesAt, joinedAt, joinedAt,
                ))
                fixtures += id
                for (participant in listOf(host, guest)) {
                    jdbc.update(
                        "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
                        id, participant, joinedAt,
                    )
                }
                return id
            }

            fun cancel(id: Any, actor: Long? = guest) =
                mvc.perform(delete("$CREATE/$id/participants/me").apply {
                    if (actor != null) header(HttpHeaders.AUTHORIZATION, authorization(actor))
                })

            fun participantCount(id: Long): Int {
                val response = mvc.perform(get("/api/gatherings").param("filter", "IMPROMPTU")
                    .header(HttpHeaders.AUTHORIZATION, authorization(guest)))
                    .andExpect(status().isOk).andReturn().response.contentAsString
                return mapper.readTree(response).path("items").first { it.path("id").asLong() == id }
                    .path("participantCount").asInt()
            }

            try {
                val open = fixture("취소 가능")
                cancel(open, null).andExpect(status().isUnauthorized)
                cancel("invalid").andExpect(status().isBadRequest)
                cancel(open, pending).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
                cancel(open, host).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_HOST_CANNOT_CANCEL"))
                cancel(open, outsider).andExpect(status().isConflict)
                cancel(Long.MAX_VALUE).andExpect(status().isNotFound)
                jdbc.update("UPDATE impromptu SET open_chat_url='example.test/chat' WHERE id=?", open)
                mvc.perform(get("$CREATE/$open").header(HttpHeaders.AUTHORIZATION, authorization(guest)))
                    .andExpect(jsonPath("$.openChatUrl").value("example.test/chat"))
                participantCount(open) shouldBe 2
                cancel(open).andExpect(status().isNoContent).andReturn().response.contentAsString shouldBe ""
                cancel(open).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_CANCELLATION_CONFLICT"))
                participantCount(open) shouldBe 1
                mvc.perform(get("$CREATE/$open").header(HttpHeaders.AUTHORIZATION, authorization(guest)))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.openChatUrl").isEmpty)
                mvc.perform(get("$CREATE/$open/participants").header(HttpHeaders.AUTHORIZATION, authorization(guest)))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.participants.length()").value(1))
                    .andExpect(jsonPath("$.participants[0].isHost").value(true))
                jdbc.queryForObject(
                    "SELECT cancelled_at FROM impromptu_participants WHERE impromptu_id=? AND user_id=?",
                    OffsetDateTime::class.java, open, guest,
                ) shouldBe now
                jdbc.queryForObject(
                    "SELECT cancelled_at FROM impromptu_participants WHERE impromptu_id=? AND user_id=?",
                    OffsetDateTime::class.java, open, host,
                ) shouldBe null

                val closed = fixture("예정 마감", closesAt = now)
                val started = fixture("정시 시작", schedule = "00:00", closesAt = now)
                val manuallyClosed = fixture("직접 마감")
                mvc.perform(put("$CREATE/$manuallyClosed/recruitment/close")
                    .header(HttpHeaders.AUTHORIZATION, authorization(host)))
                    .andExpect(status().isNoContent)
                cancel(manuallyClosed).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("IMPROMPTU_CANCELLATION_CONFLICT"))
                participantCount(manuallyClosed) shouldBe 2
                for (id in listOf(closed, started)) {
                    cancel(id).andExpect(status().isConflict)
                }
                val deleted = fixture("삭제")
                val hidden = fixture("관리자 숨김")
                val ineligible = fixture("방장 자격 상실")
                jdbc.update("UPDATE impromptu SET deleted_at=? WHERE id=?", now, deleted)
                jdbc.update("UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id=?", now, hidden)
                jdbc.update("UPDATE impromptu SET host_ineligible_at=? WHERE id=?", now, ineligible)
                for (id in listOf(deleted, hidden, ineligible)) {
                    cancel(id).andExpect(status().isNotFound)
                        .andExpect(jsonPath("$.code").value("IMPROMPTU_NOT_FOUND"))
                }

                val racing = fixture("동시 마감")
                Executors.newSingleThreadExecutor().use { executor ->
                    val pendingCancel = TransactionTemplate(transactionManager).execute {
                        jdbc.update("UPDATE impromptu SET manually_closed_at=? WHERE id=?", now, racing)
                        val request = executor.submit<org.springframework.test.web.servlet.ResultActions> { cancel(racing) }
                        val stopAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        var waitingForLock = false
                        while (!waitingForLock && System.nanoTime() < stopAt) {
                            jdbc.queryForList("SELECT pg_stat_clear_snapshot()")
                            waitingForLock = jdbc.queryForObject(
                                "SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%FOR UPDATE OF i%')",
                                Boolean::class.java,
                            ) == true
                            if (!waitingForLock) Thread.sleep(20)
                        }
                        waitingForLock shouldBe true
                        request
                    }
                    requireNotNull(pendingCancel).get(5, TimeUnit.SECONDS).andExpect(status().isConflict)
                }
            } finally {
                for (id in fixtures) {
                    jdbc.update("DELETE FROM impromptu_participants WHERE impromptu_id=?", id)
                    jdbc.update("DELETE FROM impromptu WHERE id=?", id)
                }
            }
        }
    }

    given("COM-04·MEM-05 방장이 번개를 삭제할 때") {
        then("방장만 삭제할 수 있고 모집 상태와 관계없이 최초 삭제 시각과 참여 및 사진을 보존한다") {
            val host = user(30)
            val guest = user(31)
            val auth = authorization(host)
            val guestAuth = authorization(guest)
            val pending = authorization(user(32, approved = false))
            val at = NOW.atOffset(ZoneOffset.UTC)
            val createdAt = at.minusHours(2)

            fun fixture(title: String, date: String, deadlineHours: Long): Long {
                val id = requireNotNull(jdbc.queryForObject(
                    """
                    INSERT INTO impromptu
                        (host_user_id, title, body, thumbnail_reference, capacity, starts_date,
                         recruitment_deadline_at, created_at, updated_at)
                    VALUES (?, ?, '소개', ?, 2, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, host, title, "impromptu/thumbnails/$title", LocalDate.parse(date),
                    at.plusHours(deadlineHours), createdAt, createdAt,
                ))
                jdbc.update(
                    "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?), (?, ?, ?)",
                    id, host, createdAt, id, guest, createdAt,
                )
                return id
            }

            val open = fixture("삭제할 모집 중 번개", "2027-01-02", 1)
            val closed = fixture("삭제할 마감 번개", "2027-01-02", -1)
            val past = fixture("삭제할 지난 번개", "2026-12-31", -1)
            val hidden = fixture("어드민 숨김 삭제 검사", "2027-01-02", 1)
            jdbc.update("UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id=?", at, hidden)

            fun remove(id: Long, token: String) =
                mvc.perform(delete("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, token))

            fun isListed(filter: String, id: Long): Boolean {
                val response = mvc.perform(get("/api/gatherings").param("filter", filter).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk).andReturn().response.contentAsString
                return mapper.readTree(response).path("items").any {
                    it.path("type").asText() == "IMPROMPTU" && it.path("id").asLong() == id
                }
            }

            mvc.perform(delete("$CREATE/$open")).andExpect(status().isUnauthorized)
            mvc.perform(delete("$CREATE/0").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_REQUEST"))
            remove(open, pending).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            remove(open, guestAuth).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("IMPROMPTU_HOST_REQUIRED"))
            remove(Long.MAX_VALUE, auth).andExpect(status().isNotFound)
            remove(hidden, auth).andExpect(status().isNotFound)

            for (filter in listOf("ALL", "IMPROMPTU")) isListed(filter, open) shouldBe true
            for (id in listOf(open, closed, past)) {
                remove(id, auth).andExpect(status().isNoContent).andReturn().response.contentAsString shouldBe ""
                jdbc.queryForObject("SELECT deleted_at FROM impromptu WHERE id=?", OffsetDateTime::class.java, id) shouldBe at
                jdbc.queryForObject("SELECT count(*) FROM impromptu_participants WHERE impromptu_id=?", Long::class.java, id) shouldBe 2L
                jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE impromptu_id=?", Long::class.java, id) shouldBe 0L
            }

            // Exercise retry against a deletion timestamp from an earlier request.
            val firstDeletion = at.minusMinutes(1)
            jdbc.update("UPDATE impromptu SET deleted_at=? WHERE id=?", firstDeletion, open)
            remove(open, auth).andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT deleted_at FROM impromptu WHERE id=?", OffsetDateTime::class.java, open) shouldBe firstDeletion
            remove(open, guestAuth).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("IMPROMPTU_NOT_FOUND"))
            for (filter in listOf("ALL", "IMPROMPTU")) isListed(filter, open) shouldBe false
            mvc.perform(get("$CREATE/$open/thumbnail-image").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isNotFound)
            val reference = "impromptu/thumbnails/삭제할 모집 중 번개"
            mvc.perform(edit(open, body(reference), auth)).andExpect(status().isNotFound)
            jdbc.queryForObject("SELECT thumbnail_reference FROM impromptu WHERE id=?", String::class.java, open) shouldBe reference
        }

        then("삭제 커밋을 기다리던 수정은 삭제된 번개를 변경할 수 없다") {
            val auth = authorization(user(33))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val created = mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
                .andReturn().response.contentAsString
            val id = mapper.readTree(created).path("id").asLong()
            Executors.newSingleThreadExecutor().use { executor ->
                val pendingEdit = requireNotNull(TransactionTemplate(transactionManager).execute {
                    val blocker = jdbc.queryForObject("SELECT pg_backend_pid()", Int::class.java)
                    mvc.perform(delete("$CREATE/$id").header(HttpHeaders.AUTHORIZATION, auth))
                        .andExpect(status().isNoContent)
                    val update = executor.submit<Int> {
                        mvc.perform(edit(id, body(ref, title = "저장되면 안 되는 수정"), auth)).andReturn().response.status
                    }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    var waiting = false
                    while (!waiting && !update.isDone && System.nanoTime() < deadline) {
                        waiting = jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM pg_locks WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid)))",
                            Boolean::class.java, blocker,
                        ) == true
                        if (!waiting) Thread.sleep(20)
                    }
                    waiting shouldBe true
                    update
                })
                pendingEdit.get(5, TimeUnit.SECONDS) shouldBe 404
            }
            jdbc.queryForObject("SELECT title FROM impromptu WHERE id=?", String::class.java, id) shouldBe "한강 러닝"
        }

        then("OpenAPI에 요청 본문 없는 삭제 계약을 제공한다") {
            val response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andReturn().response.contentAsString
            val operation = mapper.readTree(response).path("paths").path("$CREATE/{impromptuId}").path("delete")
            operation.path("security").any { it.has("userBearerAuth") } shouldBe true
            operation.has("requestBody") shouldBe false
            operation.path("responses").path("204").path("content").isEmpty shouldBe true
            for (code in listOf("204", "400", "401", "403", "404", "503")) operation.path("responses").has(code) shouldBe true
        }
    }

    given("COM-04·NOTI-02 방장이 모집 중인 번개를 수정할 때") {
        then("사진 참조를 생략하거나 null로 보내면 기존 사진을 유지하고 이름을 수정한다") {
            val auth = authorization(user(891))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val created = mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
                .andReturn().response.contentAsString
            val id = mapper.readTree(created).path("id").asLong()
            participationFixtures.add(id)

            val omitted = (mapper.readTree(body(ref, title = "사진 유지")) as ObjectNode).apply {
                remove("thumbnailReference")
            }
            val explicitNull = (mapper.readTree(body(ref, title = "사진 그대로")) as ObjectNode).apply {
                putNull("thumbnailReference")
            }
            for ((payload, title) in listOf(omitted to "사진 유지", explicitNull to "사진 그대로")) {
                val json = mapper.writeValueAsString(payload)
                mvc.perform(edit(id, json, auth)).andExpect(status().isNoContent)
                jdbc.queryForMap("SELECT title, thumbnail_reference FROM impromptu WHERE id=?", id).let {
                    it["title"] shouldBe title
                    it["thumbnail_reference"] shouldBe ref
                }
                mvc.perform(request(CREATE, json, auth)).andExpect(status().isBadRequest)
            }
            mvc.perform(edit(id, body(" ", title = "빈 사진 참조"), auth)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_REQUEST"))
        }

        then("OpenAPI에서 생성은 사진 참조가 필수이고 수정은 생략과 null을 허용한다") {
            val document = mapper.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andReturn().response.contentAsString)
            val schemas = document.path("components").path("schemas")
            val createSchema = schemas.path("CreateImpromptuRequest")
            val editSchema = schemas.path("EditImpromptuRequest")
            createSchema.path("required").any { it.asText() == "thumbnailReference" } shouldBe true
            editSchema.path("required").any { it.asText() == "thumbnailReference" } shouldBe false
            editSchema.path("properties").path("thumbnailReference").path("type").map { it.asText() }.toSet() shouldBe
                setOf("string", "null")
            document.path("paths").path("$CREATE/{impromptuId}").path("put").path("requestBody")
                .path("content").path("application/json").path("schema").path("\$ref").asText() shouldBe
                "#/components/schemas/EditImpromptuRequest"
        }

        then("권한과 사진을 검증하고 일정 변경은 유효 참여자의 알림함과 대기열에 한 번만 남긴다") {
            val host = user(10)
            val auth = authorization(host)
            val participant = user(11)
            val participantAuth = authorization(participant)
            val cancelled = user(12)
            val outsider = user(13)
            val outsiderAuth = authorization(outsider)
            val pendingAuth = authorization(user(14, approved = false))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val created = mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
                .andReturn().response.contentAsString
            val id = mapper.readTree(created).path("id").asLong()
            val at = NOW.atOffset(ZoneOffset.UTC)
            jdbc.update(
                "INSERT INTO impromptu_participants(impromptu_id,user_id,joined_at,cancelled_at) VALUES (?,?,?,NULL),(?,?,?,?)",
                id, participant, at, id, cancelled, at, at,
            )
            val foreignPhoto = reserve(outsiderAuth).also { photos.uploaded.add(it) }
            val replacement = reserve(auth).also { photos.uploaded.add(it) }
            val change = body(replacement, 2, "22:30", "22:00", "한강 저녁 러닝", null)
            mvc.perform(edit(id, change)).andExpect(status().isUnauthorized)
            mvc.perform(edit(id, change, pendingAuth)).andExpect(status().isForbidden)
            mvc.perform(edit(id, change, participantAuth)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_HOST_REQUIRED"))
            mvc.perform(edit(id, body(foreignPhoto), auth)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_PHOTO"))
            mvc.perform(edit(id, body(ref, title = "소개만 수정"), auth)).andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE impromptu_id=?", Long::class.java, id) shouldBe 0L
            jdbc.execute("ALTER TABLE notification_jobs ADD CONSTRAINT impromptu_test_alert_failure CHECK (impromptu_id <> $id)")
            try {
                mvc.perform(edit(id, change, auth)).andExpect(status().isServiceUnavailable)
                jdbc.queryForObject("SELECT thumbnail_reference FROM impromptu WHERE id=?", String::class.java, id) shouldBe ref
                jdbc.queryForObject(
                    "SELECT count(*) FROM impromptu_thumbnail_uploads WHERE reference=?", Long::class.java, replacement,
                ) shouldBe 1L
            } finally {
                jdbc.execute("ALTER TABLE notification_jobs DROP CONSTRAINT impromptu_test_alert_failure")
            }
            mvc.perform(edit(id, change, auth)).andExpect(status().isNoContent)
            mvc.perform(edit(id, change, auth)).andExpect(status().isNoContent)
            jdbc.queryForMap("SELECT title, thumbnail_reference, capacity, open_chat_url FROM impromptu WHERE id=?", id).let {
                it["title"] shouldBe "한강 저녁 러닝"
                it["thumbnail_reference"] shouldBe replacement
                it["capacity"] shouldBe 2
                it["open_chat_url"] shouldBe null
            }
            jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE impromptu_id=?", Long::class.java, id) shouldBe 1L
            jdbc.queryForList(
                "SELECT r.user_id FROM notification_recipients r JOIN notification_jobs j ON j.id=r.job_id WHERE j.impromptu_id=?",
                Long::class.java, id,
            ).toSet() shouldBe setOf(host, participant)
            mvc.perform(get("/api/users/me/notifications").header(HttpHeaders.AUTHORIZATION, participantAuth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].title").value("번개 일정이 바뀌었어요"))
                .andExpect(jsonPath("$.items[0].content").value("한강 저녁 러닝 · 2027-01-01 22:30"))
                .andExpect(jsonPath("$.items[0].navigationTarget").value("IMPROMPTU_DETAIL"))
                .andExpect(jsonPath("$.items[0].impromptuId").value(id))
            jdbc.update("UPDATE impromptu SET deleted_at=? WHERE id=?", at, id)
        }

        then("마감 후 소개 수정만 허용하고 지난 번개와 숨긴 번개는 저장을 차단한다") {
            val auth = authorization(user(15))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val created = mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
                .andReturn().response.contentAsString
            val id = mapper.readTree(created).path("id").asLong()
            jdbc.update("UPDATE impromptu SET manually_closed_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), id)
            mvc.perform(edit(id, body(ref, title = "마감 후 소개"), auth)).andExpect(status().isNoContent)
            mvc.perform(edit(id, body(ref, capacity = 2), auth)).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_EDIT_CONFLICT"))
            jdbc.update("UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id=?", NOW.atOffset(ZoneOffset.UTC), id)
            mvc.perform(edit(id, body(ref), auth)).andExpect(status().isNotFound)
            jdbc.update(
                """UPDATE impromptu SET admin_hidden_at=NULL, admin_hidden_reason=NULL, manually_closed_at=NULL,
                    created_at=?, starts_date='2026-12-31', recruitment_deadline_at=? WHERE id=?""",
                NOW.minusSeconds(7200).atOffset(ZoneOffset.UTC), NOW.minusSeconds(60).atOffset(ZoneOffset.UTC), id,
            )
            mvc.perform(edit(id, body(ref), auth)).andExpect(status().isConflict)
        }

        then("동시 마감이 번개 행을 먼저 잠그면 수정이 잠금 해제 후 변경 가능 여부를 다시 판정한다") {
            val auth = authorization(user(16))
            val ref = reserve(auth).also { photos.uploaded.add(it) }
            val created = mvc.perform(request(CREATE, body(ref), auth)).andExpect(status().isCreated)
                .andReturn().response.contentAsString
            val id = mapper.readTree(created).path("id").asLong()
            Executors.newSingleThreadExecutor().use { executor ->
                val request = requireNotNull(TransactionTemplate(transactionManager).execute {
                    val blocker = jdbc.queryForObject("SELECT pg_backend_pid()", Int::class.java)
                    jdbc.update("UPDATE impromptu SET manually_closed_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), id)
                    val update = executor.submit<Int> { mvc.perform(edit(id, body(ref, capacity = 2), auth)).andReturn().response.status }
                    val waitUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    var waiting = false
                    while (!waiting && !update.isDone && System.nanoTime() < waitUntil) {
                        waiting = jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM pg_locks WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid)))",
                            Boolean::class.java, blocker,
                        ) == true
                        if (!waiting) Thread.sleep(20)
                    }
                    waiting shouldBe true
                    update
                })
                request.get(5, TimeUnit.SECONDS) shouldBe 409
            }
            jdbc.queryForObject("SELECT capacity FROM impromptu WHERE id=?", Int::class.java, id) shouldBe 30
            jdbc.update("UPDATE impromptu SET deleted_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), id)
        }
    }

    given("COM-04·MEM-05 앱 번개 목록에 미래 일정과 비공개 일정이 함께 저장되어 있을 때") {
        then("생성순과 동률 정렬을 커서로 이어가고 현재 공개 카드만 제공한다") {
            val host = user(0)
            val cancelled = user(7)
            val outsider = user(8)
            val auth = authorization(outsider)
            val pending = authorization(user(9, approved = false))
            fun fixture(
                title: String,
                date: String = "2027-01-02",
                time: String? = null,
                createdAt: Instant = NOW.minusSeconds(3600),
                deadline: Instant = NOW.plusSeconds(3600),
            ): Long {
                val id = requireNotNull(jdbc.queryForObject(
                    """
                    INSERT INTO impromptu
                        (host_user_id, title, body, thumbnail_reference, capacity, starts_date, starts_time,
                         recruitment_deadline_at, created_at, updated_at)
                    VALUES (?, ?, '번개 소개', ?, 2, ?, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java,
                    host, title, "impromptu/thumbnails/test-$title", LocalDate.parse(date),
                    time?.let(LocalTime::parse), deadline.atOffset(ZoneOffset.UTC),
                    createdAt.atOffset(ZoneOffset.UTC), createdAt.atOffset(ZoneOffset.UTC),
                ))
                jdbc.update(
                    """
                    INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at, cancelled_at)
                    VALUES (?, ?, ?, NULL), (?, ?, ?, ?), (?, ?, ?, NULL)
                    """.trimIndent(),
                    id, host, createdAt.atOffset(ZoneOffset.UTC), id, cancelled, createdAt.atOffset(ZoneOffset.UTC),
                    NOW.atOffset(ZoneOffset.UTC), id, outsider, createdAt.atOffset(ZoneOffset.UTC),
                )
                return id
            }
            val closed = fixture("최신 마감", createdAt = NOW.minusSeconds(1800))
            jdbc.update("UPDATE impromptu SET manually_closed_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), closed)
            val timed = fixture("시간 확정", time = "08:00")
            val untimed = fixture("시간 미정")
            val started = fixture("정각에 시작", date = "2027-01-01", time = "00:00", deadline = NOW)
            fixture("이미 시작", date = "2026-12-31", time = "23:59", deadline = NOW.minusSeconds(60))
            val pastUntimed = fixture("자정에 종료", date = "2026-12-31", deadline = NOW.minusSeconds(60))
            val todayUntimed = fixture("오늘 시간 미정", date = "2027-01-01")
            val todayTimed = fixture("오늘 시작 전", date = "2027-01-01", time = "08:00")
            jdbc.update("UPDATE impromptu SET open_chat_url = 'example.test/chat' WHERE id = ?", started)
            val hidden = fixture("어드민 숨김")
            jdbc.update(
                "UPDATE impromptu SET admin_hidden_at=?, admin_hidden_reason='숨김' WHERE id=?",
                NOW.atOffset(ZoneOffset.UTC), hidden,
            )
            val unavailableIds = listOf(hidden, Long.MAX_VALUE) + listOf("deleted_at", "host_ineligible_at").map { column ->
                val id = fixture(column)
                jdbc.update("UPDATE impromptu SET $column=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), id)
                id
            }

            for (suffix in listOf("", "/participants", "/thumbnail-image")) {
                mvc.perform(get("$CREATE/$pastUntimed$suffix"))
                    .andExpect(status().isUnauthorized)
                mvc.perform(get("$CREATE/$pastUntimed$suffix").header(HttpHeaders.AUTHORIZATION, pending))
                    .andExpect(status().isForbidden)
                mvc.perform(get("$CREATE/0$suffix").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_REQUEST"))
                mvc.perform(get("$CREATE/$pastUntimed$suffix").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk)
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                unavailableIds.forEach { id ->
                    mvc.perform(get("$CREATE/$id$suffix").header(HttpHeaders.AUTHORIZATION, auth))
                        .andExpect(status().isNotFound)
                        .andExpect(jsonPath("$.code").value("IMPROMPTU_NOT_FOUND"))
                }
            }

            fun list() = get("/api/gatherings").param("filter", "IMPROMPTU")
            mvc.perform(list()).andExpect(status().isUnauthorized)
            mvc.perform(list().header(HttpHeaders.AUTHORIZATION, pending)).andExpect(status().isForbidden)
            mvc.perform(list().param("size", "101").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest)
            val first = mvc.perform(list().param("size", "2").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].id").value(closed))
                .andExpect(jsonPath("$.items[0].recruitmentStatus").value("CLOSED"))
                .andExpect(jsonPath("$.items[1].id").value(todayTimed))
                .andExpect(jsonPath("$.items[1].startsTime").value("08:00"))
                .andExpect(jsonPath("$.items[1].type").value("IMPROMPTU"))
                .andExpect(jsonPath("$.items[1].recruitmentStatus").value("RECRUITING"))
                .andExpect(jsonPath("$.items[1].participantCount").value(2))
                .andReturn().response.contentAsString
            mvc.perform(get("$CREATE/$started").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.recruitmentStatus").value("CLOSED"))
                .andExpect(jsonPath("$.recruitmentDeadlineAt").value("2026-12-31T15:00:00Z"))
                .andExpect(jsonPath("$.openChatUrl").value("example.test/chat"))
            mvc.perform(get("$CREATE/$started").header(HttpHeaders.AUTHORIZATION, authorization(cancelled)))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.openChatUrl").isEmpty)
            mvc.perform(get("$CREATE/$closed").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.recruitmentStatus").value("CLOSED"))
                .andExpect(jsonPath("$.recruitmentDeadlineAt").value(NOW.plusSeconds(3600).toString()))
            mvc.perform(get("$CREATE/$started/participants").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.participantCount").value(2))
                .andExpect(jsonPath("$.participants[0].isHost").value(true))
                .andExpect(jsonPath("$.participants[1].isMe").value(true))
                .andExpect(jsonPath("$.participants[1].teamName").isEmpty)
            mvc.perform(get("$CREATE/$started/thumbnail-image").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
            val cursor = mapper.readTree(first).path("nextCursor").asText()
            mvc.perform(list().param("cursor", cursor).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value(todayUntimed))
                .andExpect(jsonPath("$.items[1].id").value(timed))
                .andExpect(jsonPath("$.items[2].id").value(untimed))
                .andExpect(jsonPath("$.nextCursor").isEmpty)
            mvc.perform(get("/api/gatherings").param("cursor", cursor).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest)
            mvc.perform(get("$CREATE/$timed/thumbnail-image").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.url").value("https://photos.test/impromptu/thumbnails/test-시간 확정"))
                .andExpect(jsonPath("$.expiresAt").value("2026-12-31T15:05:00Z"))

            val later = fixture("더 늦은 개최일", date = "2027-01-03")
            repeat(19) {
                jdbc.update(
                    """
                    INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                            created_at, recruitment_closes_at)
                    VALUES (?, '소모임', '책 읽기', 'gathering/cover', 3, ?, ?)
                    """.trimIndent(),
                    host, NOW.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                    Instant.parse("2027-01-01T15:00:00Z").atOffset(ZoneOffset.UTC),
                )
            }
            fun all() = get("/api/gatherings").header(HttpHeaders.AUTHORIZATION, auth)
            val mixed = mvc.perform(all()).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.items[0].type").value("IMPROMPTU"))
                .andExpect(jsonPath("$.items[0].id").value(later))
                .andExpect(jsonPath("$.items[19].type").value("GATHERING"))
                .andExpect(jsonPath("$.items[19].startDate").value("2027-01-02"))
                .andReturn().response.contentAsString
            val mixedCursor = mapper.readTree(mixed).path("nextCursor").asText()
            val tail = mvc.perform(all().param("filter", "ALL").param("cursor", mixedCursor))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.nextCursor").isEmpty)
            listOf(closed, timed, untimed, todayUntimed, todayTimed).forEachIndexed { index, id ->
                tail.andExpect(jsonPath("$.items[$index].id").value(id))
                    .andExpect(jsonPath("$.items[$index].type").value("IMPROMPTU"))
            }
        }
    }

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

    given("COM-04·MEM-05 공개 번개에 기록을 등록할 때") {
        then("현재 참여자만 기록하며 사진 순서와 본문 경계를 지키고 예약을 한 번 소비한다") {
            val host = user(181)
            val guest = user(182)
            val hostAuth = authorization(host)
            val guestAuth = authorization(guest)
            val thumbnail = reserve(hostAuth).also { photos.uploaded.add(it) }
            fun createImpromptu(title: String, ref: String): Long {
                val result = mvc.perform(request(CREATE, body(ref, title = title), hostAuth))
                    .andExpect(status().isCreated).andReturn().response.contentAsString
                return mapper.readTree(result).path("id").asLong()
            }
            val id = createImpromptu("기록을 작성할 번개", thumbnail)
            val otherId = createImpromptu("다른 번개", reserve(hostAuth).also { photos.uploaded.add(it) })
            val records = "$CREATE/$id/records"
            val presign = "$CREATE/$id/record-photos/presign"
            fun reserveRecord(auth: String = hostAuth): String {
                val result = mvc.perform(request(presign, PHOTO, auth))
                    .andExpect(status().isOk).andReturn().response.contentAsString
                return mapper.readTree(result).path("reference").asText()
            }
            fun record(refs: List<String>, text: String? = null) =
                mapper.writeValueAsString(mapOf("body" to text, "photoReferences" to refs))

            mvc.perform(request(presign, PHOTO)).andExpect(status().isUnauthorized)
            mvc.perform(request(presign, PHOTO, guestAuth)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("IMPROMPTU_PARTICIPANT_REQUIRED"))
            jdbc.update("INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
                id, guest, NOW.atOffset(ZoneOffset.UTC))
            val guestRef = reserveRecord(guestAuth).also { photos.uploaded.add(it) }
            val refs = List(10) { reserveRecord() }
            val maximumBody = "😀".repeat(500)
            for (payload in listOf(record(emptyList()), record(refs + guestRef), record(listOf(refs.first(), refs.first())),
                record(refs, maximumBody + "a"))) {
                mvc.perform(request(records, payload, hostAuth)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_REQUEST"))
            }
            for (ref in listOf(refs.first(), guestRef, thumbnail)) {
                mvc.perform(request(records, record(listOf(ref)), hostAuth)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_IMPROMPTU_PHOTO"))
            }
            refs.forEach { photos.uploaded.add(it) }
            mvc.perform(request("$CREATE/$otherId/records", record(refs), hostAuth)).andExpect(status().isBadRequest)
            val payload = record(refs, maximumBody)
            mvc.perform(request(records, payload, hostAuth)).andExpect(status().isCreated)
            jdbc.queryForObject(
                "SELECT array_to_string(photo_references, ',') FROM impromptu_records WHERE impromptu_id=? AND author_user_id=?",
                String::class.java, id, host,
            ) shouldBe refs.joinToString(",")
            jdbc.queryForObject(
                "SELECT char_length(body) FROM impromptu_records WHERE impromptu_id=? AND author_user_id=?",
                Int::class.java, id, host,
            ) shouldBe 500
            mvc.perform(request(records, payload, hostAuth)).andExpect(status().isBadRequest)

            mvc.perform(request(records, record(listOf(guestRef), "참여자 기록"), guestAuth)).andExpect(status().isCreated)
            val cancelledRef = reserveRecord(guestAuth).also { photos.uploaded.add(it) }
            mvc.perform(delete("$CREATE/$id/participants/me").header(HttpHeaders.AUTHORIZATION, guestAuth))
                .andExpect(status().isNoContent)
            fun recordCount(author: Long) = jdbc.queryForObject(
                "SELECT count(*) FROM impromptu_records WHERE impromptu_id=? AND author_user_id=?",
                Long::class.java, id, author,
            )
            recordCount(guest) shouldBe 0L
            recordCount(host) shouldBe 1L
            mvc.perform(request(records, record(listOf(cancelledRef)), guestAuth)).andExpect(status().isForbidden)
            mvc.perform(post("$CREATE/$id/participants").header(HttpHeaders.AUTHORIZATION, guestAuth))
                .andExpect(status().isNoContent)
            recordCount(guest) shouldBe 0L
            jdbc.update("UPDATE impromptu SET manually_closed_at=created_at WHERE id=?", id)
            val closedRef = reserveRecord().also { photos.uploaded.add(it) }
            mvc.perform(request(records, record(listOf(closedRef)), hostAuth)).andExpect(status().isCreated)
            jdbc.queryForObject(
                "SELECT count(*) FROM impromptu_records WHERE impromptu_id=? AND body IS NULL", Long::class.java, id,
            ) shouldBe 1L

            val hiddenRef = reserveRecord().also { photos.uploaded.add(it) }
            jdbc.update("UPDATE impromptu SET deleted_at=created_at WHERE id=?", id)
            mvc.perform(request(records, record(listOf(hiddenRef)), hostAuth)).andExpect(status().isNotFound)
            mvc.perform(request(presign, PHOTO, hostAuth)).andExpect(status().isNotFound)
        }
    }

    given("COM-04·MEM-05 공개 번개의 기록을 조회할 때") {
        then("비참여자에게 기록과 사진을 순서대로 반환하고 탈퇴한 작성자를 비식별화한다") {
            val host = user(191)
            val author = user(192)
            val readerAuth = authorization(user(193))
            val pendingAuth = authorization(user(194, approved = false))
            val hostAuth = authorization(host)
            val thumbnail = reserve(hostAuth).also { photos.uploaded.add(it) }
            val id = mapper.readTree(mvc.perform(request(CREATE, body(thumbnail), hostAuth))
                .andExpect(status().isCreated).andReturn().response.contentAsString).path("id").asLong()
            participationFixtures += id
            val path = "$CREATE/$id/records"

            fun list() = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, readerAuth))
                .andExpect(status().isOk)
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))

            mvc.perform(get(path)).andExpect(status().isUnauthorized)
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, pendingAuth)).andExpect(status().isForbidden)
            mvc.perform(get("$CREATE/0/records").header(HttpHeaders.AUTHORIZATION, readerAuth))
                .andExpect(status().isBadRequest)
            list().andExpect(content().json("[]"))

            val time = NOW.atOffset(ZoneOffset.UTC)
            jdbc.update(
                "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
                id, author, time,
            )
            fun insertRecord(userId: Long, text: String?, first: String, second: String, at: java.time.OffsetDateTime) =
                jdbc.queryForObject(
                    """
                    INSERT INTO impromptu_records (impromptu_id, author_user_id, body, photo_references, created_at)
                    VALUES (?, ?, ?, ARRAY[?, ?], ?) RETURNING id
                    """.trimIndent(),
                    Long::class.java, id, userId, text, first, second, at,
                )

            val firstId = insertRecord(host, "첫 기록", "two", "one", time)
            val lowerTimeId = insertRecord(host, "먼저 작성된 기록", "three", "four", time.minusSeconds(1))
            val lastId = insertRecord(author, null, "five", "six", time)
            jdbc.update("UPDATE users SET name=NULL, deleted_at=? WHERE id=?", time, author)

            val result = mapper.readTree(list().andReturn().response.contentAsString)
            result.values().map { it.path("recordId").asLong() } shouldBe listOf(lowerTimeId, firstId, lastId)
            result[1].path("authorUserId").asLong() shouldBe host
            result[1].path("authorName").asText() shouldBe "번개 사용자 191"
            result[1].path("createdAt").asText() shouldBe NOW.toString()
            result[1].path("body").asText() shouldBe "첫 기록"
            result[1].path("photos").values().map { it.path("url").asText() } shouldBe
                listOf("https://photos.test/two", "https://photos.test/one")
            result[1].at("/photos/0/expiresAt").asText() shouldBe NOW.plusSeconds(300).toString()
            result[2].path("authorUserId").isNull shouldBe true
            result[2].path("authorName").asText() shouldBe "탈퇴 사용자"
            result[2].path("body").asText() shouldBe ""
            result[2].at("/photos/0/url").asText() shouldBe "https://photos.test/five"

            jdbc.update(
                "UPDATE impromptu SET admin_hidden_at=created_at, admin_hidden_reason='숨김' WHERE id=?", id,
            )
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, readerAuth)).andExpect(status().isNotFound)
            jdbc.update(
                "UPDATE impromptu SET admin_hidden_at=NULL, admin_hidden_reason=NULL, host_ineligible_at=created_at WHERE id=?",
                id,
            )
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, readerAuth)).andExpect(status().isNotFound)
            jdbc.update("UPDATE impromptu SET host_ineligible_at=NULL, deleted_at=created_at WHERE id=?", id)
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, readerAuth)).andExpect(status().isNotFound)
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
            val paths = document.path("paths")
            val list = paths.path("/api/gatherings").path("get")
            list.path("parameters").any { it.path("name").asText() == "size" } shouldBe true
            document.path("components").path("schemas").path("AppGatheringCard").path("oneOf").size() shouldBe 2
            listOf("$CREATE/{impromptuId}", "$CREATE/{id}/participants", "$CREATE/{id}/thumbnail-image", "$CREATE/{impromptuId}/records").forEach { path ->
                val responses = paths.path(path).path("get").path("responses")
                listOf("200", "400", "401", "403", "404", "503").forEach { code ->
                    responses.has(code) shouldBe true
                }
            }
            for ((suffix, success) in listOf("record-photos/presign" to "200", "records" to "201")) {
                val operation = paths.path("$CREATE/{impromptuId}/$suffix").path("post")
                operation.path("security").any { it.has("userBearerAuth") } shouldBe true
                for (code in listOf(success, "400", "401", "403", "404", "415", "503")) {
                    operation.path("responses").has(code) shouldBe true
                }
            }
            val recordList = paths.path("$CREATE/{impromptuId}/records").path("get")
            recordList.path("security").any { it.has("userBearerAuth") } shouldBe true
            val responseSchema = recordList.at("/responses/200/content/application~1json/schema")
            responseSchema.path("type").asText() shouldBe "array"
            val references = document.at("/components/schemas/CreateImpromptuRecordRequest/properties/photoReferences")
            references.path("minItems").asInt() shouldBe 1
            references.path("maxItems").asInt() shouldBe 10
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

internal class ImpromptuTestPhotos : GatheringPhotoUploadPort, GatheringPhotoReadPort {
    override fun issueReadUrl(reference: String) = "https://photos.test/$reference"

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
