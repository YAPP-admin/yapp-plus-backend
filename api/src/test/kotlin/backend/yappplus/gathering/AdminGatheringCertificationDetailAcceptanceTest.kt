package backend.yappplus.gathering

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset

private const val WEEK_DETAIL_PATH = "/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}"

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, GatheringActivityClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
internal class AdminGatheringCertificationDetailAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    users: UserPort,
    sessions: SessionPort,
    clock: Clock,
    photos: RecordingGatheringPhotos,
) : BehaviorSpec({
    val now = clock.instant().atOffset(ZoneOffset.UTC)
    val closesAt = OffsetDateTime.parse("2026-12-19T06:00:00Z")
    val mapper = JsonMapper.builder().build()
    lateinit var staffBearer: String

    beforeSpec {
        jdbc.update(
            "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt(?, gen_salt('bf', 12)))",
            "certification-detail-staff", "certification-detail-password",
        )
        val login = mvc.perform(
            post("/api/admin/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"loginId":"certification-detail-staff","password":"certification-detail-password"}"""),
        ).andExpect(status().isOk).andReturn().response
        staffBearer = "Bearer ${mapper.readTree(login.contentAsString).path("accessToken").asText()}"
    }

    fun user(number: Int) = users.create(
        "상세 작성자 $number", "+8210557090${number.toString().padStart(2, '0')}",
        OidcIdentity(OidcProvider.GOOGLE, "certification-detail-$number", null),
    ).id

    fun request(gathering: Long, week: Int) =
        get(WEEK_DETAIL_PATH, gathering, week).header(HttpHeaders.AUTHORIZATION, staffBearer)

    fun gathering(
        leader: Long,
        member: Long,
        endedAt: OffsetDateTime? = null,
        closes: OffsetDateTime = closesAt,
    ): Long {
        val id = checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                    created_at, recruitment_closes_at, activity_ended_at)
            VALUES (?, '책 모임', '매주 한 권', 'detail/cover', 3, ?, ?, ?) RETURNING id
            """.trimIndent(), Long::class.java, leader, closes.minusDays(1), closes, endedAt,
        ))
        jdbc.update(
            "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
            id, leader, member, closes.minusHours(1),
        )
        return id
    }

    fun activityPost(gathering: Long, author: Long, week: Int, at: OffsetDateTime, body: String): Long =
        checkNotNull(jdbc.queryForObject(
            """
            INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, body, photo_references)
            VALUES (?, ?, ?, ?, ?, ARRAY['detail/first', 'detail/second']) RETURNING id
            """.trimIndent(), Long::class.java, gathering, author, week, at, body,
        ))

    given("COM-03의 활동 주차에 인증 글이 여러 건 있을 때") {
        then("같은 모임과 주차의 최초 대표 글과 사진 및 최신 댓글 20개만 반환하고 삭제 시 다음 글로 바뀐다") {
            val leader = user(1)
            val member = user(2)
            val gathering = gathering(leader, member)
            val otherGathering = gathering(leader, member)
            val firstAt = closesAt.plusHours(2)
            activityPost(otherGathering, leader, 1, closesAt.plusHours(1), "다른 소모임")
            activityPost(gathering, member, 2, now.minusHours(1), "다른 주차")
            val insertedFirst = activityPost(gathering, member, 1, firstAt.plusHours(1), "나중에 작성")
            val earliest = activityPost(gathering, leader, 1, firstAt, "첫 인증")
            val tied = activityPost(gathering, member, 1, firstAt, "동률 인증")
            jdbc.update("INSERT INTO gathering_activity_post_likes (post_id, user_id) VALUES (?, ?)", earliest, member)
            for (index in 1..22) {
                jdbc.update(
                    """
                    INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at, deleted_at)
                    VALUES (?, ?, ?, ?, ?)
                    """.trimIndent(), earliest, member, "댓글 $index", now.minusMinutes(1), if (index == 22) now else null,
                )
            }
            jdbc.update(
                "UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=? WHERE id=?", now, leader,
            )

            mvc.perform(request(gathering, 1)).andExpect(status().isOk)
                .andExpect(jsonPath("$.gatheringId").value(gathering))
                .andExpect(jsonPath("$.weekNumber").value(1))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.startsAt").value("2026-12-19T06:00:00Z"))
                .andExpect(jsonPath("$.endsAt").value("2026-12-20T15:00:00Z"))
                .andExpect(jsonPath("$.representativePost.id").value(earliest))
                .andExpect(jsonPath("$.representativePost.body").value("첫 인증"))
                .andExpect(jsonPath("$.representativePost.authorName").value("탈퇴 사용자"))
                .andExpect(jsonPath("$.representativePost.photoUrls[0]").value("https://photos.test/detail/first"))
                .andExpect(jsonPath("$.representativePost.photoUrls[1]").value("https://photos.test/detail/second"))
                .andExpect(jsonPath("$.representativePost.likeCount").value(1))
                .andExpect(jsonPath("$.representativePost.commentCount").value(21))
                .andExpect(jsonPath("$.representativePost.comments.length()").value(20))
                .andExpect(jsonPath("$.representativePost.comments[0].authorName").value("상세 작성자 2"))
                .andExpect(jsonPath("$.representativePost.comments[0].body").value("댓글 21"))
                .andExpect(jsonPath("$.representativePost.comments[19].body").value("댓글 2"))
                .andExpect(jsonPath("$.representativePost.photoReferences").doesNotExist())

            val posts = get("$WEEK_DETAIL_PATH/posts", gathering, 1).header(HttpHeaders.AUTHORIZATION, staffBearer)
            mvc.perform(posts).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value(earliest))
                .andExpect(jsonPath("$.items[0].comments.length()").value(20))
                .andExpect(jsonPath("$.items[1].id").value(tied))
                .andExpect(jsonPath("$.items[2].id").value(insertedFirst))
            mvc.perform(get("$WEEK_DETAIL_PATH/posts", gathering, 1)).andExpect(status().isUnauthorized)
            mvc.perform(posts.param("cursor", "invalid")).andExpect(status().isBadRequest)
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id=?", now, earliest)
            mvc.perform(get("$WEEK_DETAIL_PATH/posts", gathering, 1).header(HttpHeaders.AUTHORIZATION, staffBearer))
                .andExpect(jsonPath("$.items.length()").value(2))
            mvc.perform(request(gathering, 1)).andExpect(status().isOk)
                .andExpect(jsonPath("$.representativePost.id").value(tied))
            jdbc.update("UPDATE gathering_activity_posts SET deleted_at=? WHERE id IN (?, ?)", now, tied, insertedFirst)
            mvc.perform(request(gathering, 1)).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("NOT_CERTIFIED"))
                .andExpect(jsonPath("$.representativePost").doesNotExist())
        }
    }

    given("MEM-05와 YAP-207의 Staff 주차 상세 조회 조건") {
        then("이번 주 미인증을 진행 중으로 표시하고 일반 사용자, 미래 주차, 잘못된 ID는 거절하고 종료 모임의 마지막 주를 조회한다") {
            val leader = user(3)
            val member = user(4)
            val active = gathering(leader, member)
            val ended = gathering(leader, member, endedAt = now)
            val recruiting = gathering(leader, member, closes = now.plusHours(1))
            val deleted = gathering(leader, member)
            jdbc.update("UPDATE gatherings SET deleted_at=? WHERE id=?", now, deleted)
            val issued = photos.issued.get()

            mvc.perform(get(WEEK_DETAIL_PATH, active, 2)).andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
            val appBearer = "Bearer ${sessions.issue(leader, now.toInstant()).accessToken}"
            mvc.perform(get(WEEK_DETAIL_PATH, active, 2).header(HttpHeaders.AUTHORIZATION, appBearer))
                .andExpect(status().isUnauthorized)
            mvc.perform(request(active, 2)).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.representativePost").doesNotExist())
            for ((id, week) in listOf(active to 3, active to 15, 0L to 1)) {
                mvc.perform(request(id, week)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_GATHERING_REQUEST"))
            }
            mvc.perform(get(WEEK_DETAIL_PATH, active, "invalid").header(HttpHeaders.AUTHORIZATION, staffBearer))
                .andExpect(status().isBadRequest)
            mvc.perform(request(ended, 1)).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("NOT_CERTIFIED"))
            mvc.perform(request(recruiting, 1)).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_ACTIVE"))
            mvc.perform(request(deleted, 1)).andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("GATHERING_NOT_FOUND"))
            photos.issued.get() shouldBe issued
        }
    }

    given("생성된 OpenAPI의 백오피스 주차 상세 계약") {
        then("Staff 보안과 경로 변수 및 상태별 응답을 문서화한다") {
            val raw = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString
            val document = mapper.readTree(raw)
            val operation = document.path("paths").path(WEEK_DETAIL_PATH).path("get")
            operation.path("security").any { it.has("staffBearerAuth") } shouldBe true
            operation.path("parameters").map { it.path("name").asText() }.toSet() shouldBe setOf("gatheringId", "weekNumber")
            operation.path("responses").fieldNames().asSequence().toSet() shouldBe setOf("200", "400", "401", "404", "409", "503")
            document.at("/components/schemas/AdminGatheringCertificationRepresentativePostResponse/properties/comments/maxItems").asInt() shouldBe 20
        }
    }
})
