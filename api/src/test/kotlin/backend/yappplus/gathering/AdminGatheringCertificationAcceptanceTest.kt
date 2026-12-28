package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post as httpPost
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

private const val CERTIFICATION_PATH = "/api/admin/gatherings/{gatheringId}/certification-status"
private val CERTIFICATION_CLOSE = OffsetDateTime.parse("2026-12-19T06:00:00Z")
private val CERTIFICATION_MONDAY = Instant.parse("2026-12-20T15:00:00Z")

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, CertificationClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminGatheringCertificationAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    mapper: ObjectMapper,
    clock: CertificationClock,
    sessions: SessionPort,
) : BehaviorSpec({
    val fixture = AdminCertificationFixture(jdbc, mvc, mapper)

    given("어드민이 소모임 생성 전 대표 사진 업로드를 준비할 때") {
        then("Staff만 사진 키와 PUT 정보를 발급받고 잘못된 메타데이터는 거절한다") {
            val path = "/api/admin/gatherings/thumbnail-images/presign"
            val token = fixture.staffToken()
            val checksum = java.util.Base64.getEncoder().encodeToString(ByteArray(32))
            val body = """{"filename":"cover.png","contentType":"image/png","sizeBytes":1024,"checksumSha256":"$checksum"}"""
            fun request(json: String) = httpPost(path).contentType(MediaType.APPLICATION_JSON).content(json)
            mvc.perform(request(body)).andExpect(status().isUnauthorized)
            mvc.perform(request(body).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.imageKey").value(org.hamcrest.Matchers.startsWith("gathering/thumbnails/")))
                .andExpect(jsonPath("$.signedHeaders['If-None-Match']").value("*"))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andExpect(jsonPath("$.uploadUrl").exists())
            for (invalid in listOf(body.replace("image/png", "image/gif"), body.replace("1024", "10485761"),
                body.replace(checksum, "invalid"), body.replace("cover.png", ""))) {
                mvc.perform(request(invalid).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isBadRequest)
            }
            val spec = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response
            val operation = mapper.readTree(spec.contentAsString).path("paths").path(path).path("post")
            operation.path("security").any { it.has("staffBearerAuth") } shouldBe true
        }
    }

    given("COM-03 활동 중인 특정 소모임을 백오피스 Staff가 조회할 때") {
        then("서울 월요일에 주차가 전환되고 첫 유효 글과 이번 주 완료 집계가 삭제 후에도 일치한다") {
            clock.now = CERTIFICATION_MONDAY.minusSeconds(1)
            val token = fixture.staffToken()
            val leader = fixture.user("모임장")
            val member = fixture.user("모임멤버")
            val gathering = fixture.gathering(leader, member)
            val other = fixture.gathering(member, leader)
            val first = fixture.post(gathering, leader, 2, CERTIFICATION_MONDAY.atOffset(ZoneOffset.UTC))
            val second = fixture.post(gathering, member, 2, CERTIFICATION_MONDAY.atOffset(ZoneOffset.UTC))
            fixture.post(gathering, member, 1, CERTIFICATION_CLOSE.plusHours(1))
            fixture.post(other, member, 2, CERTIFICATION_MONDAY.atOffset(ZoneOffset.UTC))
            val request = { get(CERTIFICATION_PATH, gathering).header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

            mvc.perform(request()).andExpect(status().isOk)
                .andExpect(jsonPath("$.participationTarget").hasJsonPath())
                .andExpect(jsonPath("$.participationTarget").isEmpty)
                .andExpect(jsonPath("$.weeks.length()").value(1))
                .andExpect(jsonPath("$.weeks[0].startsAt").value(CERTIFICATION_CLOSE.toInstant().toString()))
                .andExpect(jsonPath("$.weeks[0].endsAt").value(CERTIFICATION_MONDAY.toString()))

            clock.now = CERTIFICATION_MONDAY
            mvc.perform(request()).andExpect(status().isOk)
                .andExpect(jsonPath("$.gatheringId").value(gathering.toInt()))
                .andExpect(jsonPath("$.leaderName").value("모임장"))
                .andExpect(jsonPath("$.participantCount").value(2))
                .andExpect(jsonPath("$.currentWeekStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.completedWeekCount").value(2))
                .andExpect(jsonPath("$.countedWeekCount").value(2))
                .andExpect(jsonPath("$.weeks[0].week").value(2))
                .andExpect(jsonPath("$.weeks[0].post.id").value(first.toInt()))
                .andExpect(jsonPath("$.weeks[0].post.authorName").value("모임장"))
                .andExpect(jsonPath("$.weeks[0].post.createdAt").value(CERTIFICATION_MONDAY.toString()))

            jdbc.update("UPDATE gathering_activity_posts SET deleted_at = created_at WHERE id = ?", first)
            mvc.perform(request()).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[0].post.id").value(second.toInt()))
                .andExpect(jsonPath("$.weeks[0].post.authorName").value("모임멤버"))

            jdbc.update("UPDATE gathering_activity_posts SET deleted_at = created_at WHERE id = ?", second)
            mvc.perform(request()).andExpect(status().isOk)
                .andExpect(jsonPath("$.currentWeekStatus").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.completedWeekCount").value(1))
                .andExpect(jsonPath("$.countedWeekCount").value(1))
                .andExpect(jsonPath("$.weeks[0].post").isEmpty)

            jdbc.update("UPDATE gathering_activity_posts SET deleted_at = ? WHERE gathering_id = ? AND activity_week = 1",
                clock.now.atOffset(ZoneOffset.UTC), gathering)
            mvc.perform(request()).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks[1].status").value("NOT_CERTIFIED"))
                .andExpect(jsonPath("$.completedWeekCount").value(0))
        }
    }

    given("YAP-217 어드민이 참여 대상을 지정하고 모임멤버를 추가할 때") {
        then("모임장은 대상에서 제외하고 멤버는 같은 기수에서 분류가 일치해야 하며 인증 현황에 선택값을 반환한다") {
            clock.now = CERTIFICATION_CLOSE.minusDays(1).toInstant()
            val authorization = "Bearer ${fixture.staffToken()}"
            val current = fixture.generation(21701, LocalDate.of(2026, 12, 1))
            val past = fixture.generation(21702, LocalDate.of(2025, 12, 1))
            val other = fixture.generation(21703, LocalDate.of(2024, 12, 1))
            val leader = fixture.approvedUser("대상 기수 밖 모임장")
            val matching = fixture.approvedUser("대상 활동회원")
            val mismatched = fixture.approvedUser("기수와 분류가 다른 소속인 회원")
            val activeStaff = fixture.approvedUser("활동 운영진")
            val formerStaff = fixture.approvedUser("이전 운영진")
            val pending = fixture.user("미승인 회원")
            val withdrawn = fixture.approvedUser("탈퇴 회원")
            fixture.membership(matching, current, "PLAYER")
            fixture.membership(mismatched, current, "OB")
            fixture.membership(mismatched, other, "PLAYER")
            fixture.membership(activeStaff, current, "STAFF")
            fixture.membership(formerStaff, past, "STAFF")
            fixture.membership(formerStaff, current, "OB")
            fixture.membership(withdrawn, current, "WITHDRAWN")

            fun create(body: String, token: String = authorization) = mvc.perform(
                httpPost("/api/admin/gatherings").header(HttpHeaders.AUTHORIZATION, token)
                    .contentType(MediaType.APPLICATION_JSON).content(body),
            )
            fun add(gathering: Long, user: Long) = mvc.perform(
                put("/api/admin/gatherings/{gatheringId}/members/{userId}", gathering, user)
                    .header(HttpHeaders.AUTHORIZATION, authorization),
            )
            val body = """
                {"leaderUserId":$leader,"title":"대상 지정 소모임","description":"참여 자격",
                "thumbnailReference":"gathering/thumbnail","memberUserIds":[$matching],"startDate":"2026-12-19","endDate":"2027-02-28",
                "participationTarget":{"generationIds":[$current,$past],"memberCategories":["PLAYER","ACTIVE_STAFF","FORMER_STAFF"]}}
            """.trimIndent()

            create(body, "Bearer ${sessions.issue(leader, clock.now).accessToken}").andExpect(status().isUnauthorized)
            create(body.replace("2027-02-28", "2027-03-02")).andExpect(status().isBadRequest)
            create(body.replace("[$matching]", "[]")).andExpect(status().isBadRequest)
            create(body.replace("[$matching]", "[$leader]")).andExpect(status().isBadRequest)
            create(body.replace("[$matching]", "[$matching,$mismatched]")).andExpect(status().isUnprocessableContent)
            create(body.replace("[$current,$past]", "[]")).andExpect(status().isBadRequest)
            create(body.replace("[$current,$past]", "[$current,$current]")).andExpect(status().isBadRequest)
            create(body.replace("$past]", "${Long.MAX_VALUE}]")).andExpect(status().isBadRequest)
            create(body.replace("PLAYER", "WITHDRAWN")).andExpect(status().isBadRequest)
            create(body.replace("""["PLAYER","ACTIVE_STAFF","FORMER_STAFF"]""", "[0]")).andExpect(status().isBadRequest)
            create(body.replace("""{"leaderUserId":$leader,""", """{"leaderUserId":$pending,""")).andExpect(status().isUnprocessableContent)
            jdbc.queryForObject("SELECT count(*) FROM gatherings WHERE title = '대상 지정 소모임'", Int::class.java) shouldBe 0

            val response = create(body).andExpect(status().isCreated)
                .andExpect(jsonPath("$.participationTarget.generationIds.length()").value(2))
                .andReturn().response
            val gathering = mapper.readTree(response.contentAsString).path("gatheringId").asLong()
            for (user in listOf(mismatched, pending, withdrawn)) {
                add(gathering, user).andExpect(status().isUnprocessableContent)
                    .andExpect(jsonPath("$.code").value("GATHERING_PARTICIPANT_INELIGIBLE"))
            }
            for (user in listOf(matching, matching, activeStaff, formerStaff)) {
                add(gathering, user).andExpect(status().isNoContent)
            }
            val memberPath = "/api/admin/gatherings/{gatheringId}/members/{userId}"
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(memberPath, gathering, activeStaff)
                .header(HttpHeaders.AUTHORIZATION, authorization)).andExpect(status().isNoContent)
            val updated = body.substringBefore(""" "participationTarget" """.trim()).trimEnd().removeSuffix(",") + "}"
            mvc.perform(put("/api/admin/gatherings/{gatheringId}", gathering)
                .header(HttpHeaders.AUTHORIZATION, authorization).contentType(MediaType.APPLICATION_JSON)
                .content(updated.replace(":$leader,", ":$activeStaff,").replace("[$matching]", "[$matching,$formerStaff,$leader]")))
                .andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT leader_user_id FROM gatherings WHERE id=?", Long::class.java, gathering) shouldBe activeStaff
            val unrestricted = fixture.gathering(leader, closesAt = CERTIFICATION_CLOSE)
            add(unrestricted, mismatched).andExpect(status().isNoContent)
            add(unrestricted, withdrawn).andExpect(status().isUnprocessableContent)

            clock.now = CERTIFICATION_CLOSE.toInstant()
            mvc.perform(get(CERTIFICATION_PATH, gathering).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.participantCount").value(4))
                .andExpect(jsonPath("$.participationTarget.generations[0].generationNumber").value(21702))
                .andExpect(jsonPath("$.participationTarget.generations[1].generationId").value(current))
                .andExpect(jsonPath("$.participationTarget.memberCategories.length()").value(3))
                .andExpect(jsonPath("$.participationTarget.memberCategories[2]").value("FORMER_STAFF"))
        }
    }

    given("ADM-01 Staff 토큰과 소모임 활동 기간을 검증할 때") {
        then("일반 사용자 토큰을 거부하고 ID 오류와 모집·반려·종료 상태를 구분한다") {
            clock.now = CERTIFICATION_MONDAY
            val leader = fixture.user("기간 모임장")
            val member = fixture.user("기간 멤버")
            val active = fixture.gathering(leader, member)
            val recruiting = fixture.gathering(leader, closesAt = clock.now.plusSeconds(1).atOffset(ZoneOffset.UTC))
            val rejected = fixture.gathering(leader)
            val ended = fixture.gathering(leader, member, endedAt = clock.now.atOffset(ZoneOffset.UTC))
            val naturallyEnded = fixture.gathering(leader, member, closesAt = CERTIFICATION_CLOSE.minusWeeks(13))
            val deleted = fixture.gathering(leader, member)
            jdbc.update("UPDATE gatherings SET deleted_at = ? WHERE id = ?", clock.now.atOffset(ZoneOffset.UTC), deleted)
            val token = fixture.staffToken()
            val userSession = sessions.issue(leader, clock.now)
            val request = { id: Any -> get(CERTIFICATION_PATH, id).header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

            mvc.perform(get(CERTIFICATION_PATH, active)).andExpect(status().isUnauthorized)
            mvc.perform(get(CERTIFICATION_PATH, active).header(HttpHeaders.AUTHORIZATION, "Bearer ${userSession.accessToken}"))
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            for (id in listOf(0, "invalid")) {
                mvc.perform(request(id)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
            mvc.perform(request(deleted)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
            clock.now = CERTIFICATION_MONDAY.minusSeconds(1)
            mvc.perform(request(naturallyEnded)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks.length()").value(14))
            clock.now = CERTIFICATION_MONDAY

            mvc.perform(request(ended)).andExpect(status().isOk)
                .andExpect(jsonPath("$.weeks.length()").value(1))
                .andExpect(jsonPath("$.currentWeekStatus").value("NOT_CERTIFIED"))
            mvc.perform(request(naturallyEnded)).andExpect(status().isOk)
                .andExpect(jsonPath("$.countedWeekCount").value(14))
            for (id in listOf(recruiting, rejected)) {
                mvc.perform(request(id)).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("GATHERING_NOT_ACTIVE"))
            }
        }

        then("생성 OpenAPI에 Staff 인증과 현황 응답 계약이 표시된다") {
            val path = "$.paths['$CERTIFICATION_PATH'].get"
            mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andExpect(jsonPath("$path.security[0].staffBearerAuth").isArray)
                .andExpect(jsonPath("$path.responses['200'].content['application/json'].schema['\$ref']").isNotEmpty)
                .andExpect(jsonPath("$path.responses['409']").exists())
        }
    }
})

private class AdminCertificationFixture(
    private val jdbc: JdbcTemplate,
    private val mvc: MockMvc,
    private val mapper: ObjectMapper,
) {
    fun staffToken(): String {
        val loginId = "cert-${UUID.randomUUID().toString().take(12)}"
        jdbc.update("INSERT INTO staff(login_id, password_hash) VALUES (?, ?)", loginId, STAFF_TEST_PASSWORD_HASH)
        val response = mvc.perform(
            httpPost("/api/admin/auth/sessions").contentType(MediaType.APPLICATION_JSON)
                .content("""{"loginId":"$loginId","password":"test-password"}"""),
        ).andExpect(status().isOk).andReturn().response
        return mapper.readTree(response.contentAsString).path("accessToken").asText()
    }

    private var nextUserNumber = 1

    fun user(name: String): Long = checkNotNull(jdbc.queryForObject(
        "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'GOOGLE', ?) RETURNING id",
        Long::class.java, name, "+82107731${(nextUserNumber++).toString().padStart(4, '0')}", UUID.randomUUID().toString(),
    ))

    fun approvedUser(name: String): Long = user(name).also {
        jdbc.update(
            "INSERT INTO members (user_id, review_status, review_source, role, reviewed_at) VALUES (?, 'APPROVED', 'AUTOMATIC', 'PLAYER', now())",
            it,
        )
    }

    fun generation(number: Int, start: LocalDate): Long = checkNotNull(jdbc.queryForObject(
        "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
        Long::class.java, number, "${number}기", start, start.plusMonths(3),
    ))

    fun membership(user: Long, generation: Long, status: String) {
        val at = CERTIFICATION_CLOSE.minusDays(10)
        jdbc.update(
            """
            INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at, withdrawn_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            user, generation, if (status == "STAFF") "STAFF" else "PLAYER", status, at, at, at.takeIf { status == "WITHDRAWN" },
        )
    }

    fun gathering(
        leader: Long,
        member: Long? = null,
        closesAt: OffsetDateTime = CERTIFICATION_CLOSE,
        endedAt: OffsetDateTime? = null,
    ): Long {
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity, created_at,
                                    recruitment_closes_at, activity_ended_at)
            VALUES (?, '인증 모임', '주차 인증 테스트', 'thumbnail', 5, ?, ?, ?) RETURNING id
            """.trimIndent(),
            Long::class.java, leader, closesAt.minusDays(2), closesAt, endedAt,
        ))
        member?.let {
            jdbc.update(
                "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                id, leader, it, closesAt.minusDays(1),
            )
        }
        return id
    }

    fun post(gathering: Long, author: Long, week: Int, createdAt: OffsetDateTime): Long = checkNotNull(jdbc.queryForObject(
        """
        INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, photo_references, created_at)
        VALUES (?, ?, ?, ARRAY['photo'], ?) RETURNING id
        """.trimIndent(),
        Long::class.java, gathering, author, week, createdAt,
    ))
}

@TestConfiguration(proxyBeanMethods = false)
internal class CertificationClockConfiguration {
    @Bean
    @Primary
    fun thumbnailPhotos() = RecordingGatheringPhotos()

    @Bean
    @Primary
    fun certificationClock() = CertificationClock()
}

internal class CertificationClock : Clock() {
    var now: Instant = CERTIFICATION_MONDAY

    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
}
