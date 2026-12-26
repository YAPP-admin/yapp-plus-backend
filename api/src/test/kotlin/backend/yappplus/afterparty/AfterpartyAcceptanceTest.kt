package backend.yappplus.afterparty

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import com.fasterxml.jackson.databind.JsonNode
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest(classes = [YappplusApplication::class], properties = ["yappplus.auth.token.access-ttl-seconds=86400"])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, AfterpartyAcceptanceConfiguration::class)
@ApplyExtension(SpringExtension::class)
class AfterpartyAcceptanceTest @Autowired constructor(
    mvc: MockMvc, jdbc: JdbcTemplate, users: UserPort, sessions: SessionPort, clock: AfterpartyHttpClock,
) : BehaviorSpec({
    val mapper = JsonMapper.builder().build()
    val sequence = AtomicInteger(81000)
    fun json(raw: String): JsonNode = mapper.readTree(raw)
    fun fixture(count: Int = 3): HttpFixture {
        clock.time.set(Instant.now().truncatedTo(ChronoUnit.MICROS))
        val n = sequence.incrementAndGet()
        val date = LocalDate.of(2700, 1, 1).plusDays((n - 81000L) * 2)
        val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'HTTP 뒤풀이 기수',?,?) RETURNING id", Long::class.java, n, date, date.plusDays(1))!!
        val staffName = "afterparty-http-$n"
        jdbc.update("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH')", staffName)
        val staff = json(mvc.perform(post("/api/admin/auth/sessions").contentType(MediaType.APPLICATION_JSON)
            .content("""{"loginId":"$staffName","password":"test-password"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString)["accessToken"].asText()
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'HTTP 팀') RETURNING id", Long::class.java, generation)!!
        val people = (1..count).map { index ->
            val u = sequence.incrementAndGet()
            val role = if (index == count) "STAFF" else "PLAYER"
            val user = users.create("투표자$index", "+8210${u}000", OidcIdentity(OidcProvider.GOOGLE, "afterparty-http-$u", null))
            jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role=?,reviewed_at=now() WHERE user_id=?", role, user.id)
            val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id=?",Long::class.java,user.id)!!
            jdbc.update("""INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at,team_id)
                VALUES (?,?,?,?,?,'SERVER',now(),now(),?)""", user.id, memberId, generation, role, role, team)
            user.id to sessions.issue(user.id, clock.instant()).accessToken
        }
        return HttpFixture(generation, staff, people, clock.instant().plusSeconds(7200), clock.instant().plusSeconds(3600))
    }
    fun create(f: HttpFixture, title: String = "뒤풀이", body: String = f.body(title)): JsonNode = json(mvc.perform(post("/api/admin/generations/${f.generation}/afterparties")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.staffToken}").contentType(MediaType.APPLICATION_JSON)
        .content(body)).andExpect(status().isCreated).andExpect(header().exists("Location"))
        .andReturn().response.contentAsString)

    given("운영진 생성과 초대 대상자의 앱 투표") {
        then("미리보기·생성·기본 조회·투표·팀 집계·수동 정정이 실제 HTTP와 DB에서 연동된다") {
            val f = fixture()
            mvc.perform(get("/api/admin/generations/${f.generation}/afterparties/recipient-count")
                .header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}").param("roles","PLAYER","STAFF"))
                .andExpect(status().isOk).andExpect(jsonPath("$.recipientCount").value(3))
            val created = create(f, "  첫 뒤풀이  ")
            val id = created["afterpartyId"].asLong()
            created["title"].asText() shouldBe "첫 뒤풀이"
            created["hyperlink"].isNull shouldBe true
            created["counts"]["totalCount"].asInt() shouldBe 3
            val token = f.people[0].second
            mvc.perform(get("/api/afterparties").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].afterpartyId").value(id))
            mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.response").value("UNANSWERED"))
                .andExpect(jsonPath("$.attendingCount").isEmpty)
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("AFTERPARTY_RESPONSE_REQUIRED"))
            val vote = json(mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val recipient = vote["recipientId"].asLong()
            clock.time.set(clock.instant().plusSeconds(30))
            val same = json(mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            same["respondedAt"] shouldBe vote["respondedAt"]
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.attendingCount").value(1))
                .andExpect(jsonPath("$.items[0].isMe").value(true))
                .andExpect(jsonPath("$.items[0].userId").value(f.people[0].first))
            mvc.perform(get("/api/admin/afterparties/$id/team-responses").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.groups.length()").value(2))
            clock.time.set(f.start)
            mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("AFTERPARTY_VOTING_CLOSED"))
            mvc.perform(put("/api/admin/afterparties/$id/recipients/$recipient/response")
                .header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"NOT_ATTENDING"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.response").value("NOT_ATTENDING"))
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.attendingCount").value(0))
            mvc.perform(put("/api/admin/afterparties/$id/recipients/$recipient/response")
                .header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"UNANSWERED"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.respondedAt").isEmpty)
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isForbidden)
            jdbc.queryForObject("SELECT count(*) FROM afterparty_response_histories WHERE recipient_id=?",Int::class.java,recipient) shouldBe 2
            mvc.perform(get("/api/afterparties").param("filter","CLOSED").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].state").value("ENDED"))
        }
        then("COM-01 진행 중 목록은 상세와 동일한 본인 응답을 최초 저장과 수정 직후 반환한다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            val token = f.people[0].second

            fun assertOwnResponse(accessToken: String, expected: String, respondedCount: Int) {
                mvc.perform(get("/api/afterparties").param("filter", "OPEN")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].afterpartyId").value(id))
                    .andExpect(jsonPath("$.items[0].response").value(expected))
                    .andExpect(jsonPath("$.items[0].respondedCount").value(respondedCount))
                mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.response").value(expected))
            }

            assertOwnResponse(token, "UNANSWERED", 0)
            for (response in listOf("ATTENDING", "NOT_ATTENDING")) {
                mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content("""{"response":"$response"}"""))
                    .andExpect(status().isOk)
                assertOwnResponse(token, response, 1)
                assertOwnResponse(f.people[1].second, "UNANSWERED", 1)
            }
        }
        then("운영진 응답도 마감 전 사용자가 덮어쓸 수 있고 승인 후 새 회원은 자동 초대하지 않는다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            val recipient = jdbc.queryForObject("SELECT id FROM afterparty_recipients WHERE afterparty_id=? AND user_id=?",Long::class.java,id,f.people[0].first)!!
            mvc.perform(put("/api/admin/afterparties/$id/recipients/$recipient/response").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"NOT_ATTENDING"}"""))
                .andExpect(status().isOk)
            mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.response").value("ATTENDING"))
            val outsider = fixture().people[0].second
            mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer $outsider"))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("AFTERPARTY_NOT_FOUND"))
            mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $outsider")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isNotFound)
        }
    }
    given("운영진의 제목·소개 글·일정 수정") {
        fun body(start: Instant, deadline: Instant, title: String = "제목", content: String = "내용") =
            """{"title":"$title","content":"$content","startsAt":"$start","deadline":"$deadline"}"""
        fun edit(f: HttpFixture, id: Long, body: String, token: String = f.staffToken) = mvc.perform(patch("/api/admin/afterparties/$id")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType(MediaType.APPLICATION_JSON).content(body))
        fun vote(id: Long, token: String) = mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
            .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
        then("별도 하이퍼링크를 저장하고 조회하며 수정 시 교체·유지·삭제한다") {
            val f = fixture()
            val initial = "https://example.com/place?from=party#map"
            val replacement = "http://example.org/new"
            val created = create(f, body = f.body().dropLast(1) + ""","hyperlink":"  $initial  "}""")
            val id = created["afterpartyId"].asLong()
            created["hyperlink"].asText() shouldBe initial
            created["content"].asText() shouldBe "내용"

            mvc.perform(get("/api/admin/generations/${f.generation}/afterparties")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.staffToken}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].hyperlink").value(initial))
            val appDetail = get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.people[0].second}")
            mvc.perform(appDetail).andExpect(status().isOk).andExpect(jsonPath("$.hyperlink").value(initial))

            val patchBody = body(f.start, f.deadline)
            edit(f, id, patchBody.dropLast(1) + ""","hyperlink":"$replacement"}""")
                .andExpect(status().isOk).andExpect(jsonPath("$.hyperlink").value(replacement))
            edit(f, id, patchBody)
                .andExpect(status().isOk).andExpect(jsonPath("$.hyperlink").value(replacement))

            listOf("123", "[]", "\" \"", "\"/relative\"", "\"https:opaque\"", "\"javascript:alert(1)\"",
                "\"https://example.org/${"a".repeat(2048)}\"").forEach { invalid ->
                edit(f, id, patchBody.dropLast(1) + ""","hyperlink":$invalid}""")
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            }
            mvc.perform(get("/api/admin/afterparties/$id").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.staffToken}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.hyperlink").value(replacement))

            edit(f, id, patchBody.dropLast(1) + ""","hyperlink":null}""")
                .andExpect(status().isOk).andExpect(jsonPath("$.hyperlink").hasJsonPath()).andExpect(jsonPath("$.hyperlink").isEmpty)
            mvc.perform(appDetail).andExpect(status().isOk)
                .andExpect(jsonPath("$.hyperlink").hasJsonPath()).andExpect(jsonPath("$.hyperlink").isEmpty)
        }
        then("시작 전까지 제목·소개 글·일정을 바꾸고 초대 대상과 기존 응답은 유지한다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            val token = f.people[0].second
            vote(id, token).andExpect(status().isOk)
            val start = f.start.plusSeconds(86400)
            val deadline = f.deadline.plusSeconds(86400)
            edit(f, id, body(start, deadline, "  바뀐 뒤풀이  ", "  바뀐\\n내용  "))
                .andExpect(status().isOk).andExpect(jsonPath("$.title").value("바뀐 뒤풀이"))
                .andExpect(jsonPath("$.content").value("바뀐\n내용"))
                .andExpect(jsonPath("$.startsAt").value(start.toString()))
                .andExpect(jsonPath("$.deadline").value(deadline.toString()))
                .andExpect(jsonPath("$.invitationRoles.length()").value(2))
                .andExpect(jsonPath("$.counts.totalCount").value(3))
                .andExpect(jsonPath("$.counts.attendingCount").value(1))
            mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.title").value("바뀐 뒤풀이"))
                .andExpect(jsonPath("$.startsAt").value(start.toString())).andExpect(jsonPath("$.response").value("ATTENDING"))
            clock.time.set(start)
            edit(f, id, body(start.plusSeconds(7200), start.plusSeconds(3600)))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("AFTERPARTY_EDIT_CLOSED"))
            jdbc.queryForObject("SELECT title FROM afterparties WHERE id=?", String::class.java, id) shouldBe "바뀐 뒤풀이"
        }
        then("마감 후 기한을 늦추면 다시 OPEN이 되어 투표할 수 있다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            clock.time.set(f.deadline)
            vote(id, f.people[0].second).andExpect(status().isConflict)
            val deadline = f.deadline.plusSeconds(1800)
            edit(f, id, body(f.start, deadline)).andExpect(status().isOk).andExpect(jsonPath("$.state").value("OPEN"))
            vote(id, f.people[0].second).andExpect(status().isOk)
            edit(f, id, body(f.start, clock.instant())).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
        }
        then("인증·대상·입력 오류를 기존 뒤풀이 오류 계약으로 거절한다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            val valid = body(f.start, f.deadline)
            edit(f, id, valid, f.people.last().second).andExpect(status().isUnauthorized)
            edit(f, 999999999, valid).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("AFTERPARTY_NOT_FOUND"))
            listOf("{}", "null", """{"title":"제목","content":"내용"}""",
                valid.replace(",\"deadline\":\"${f.deadline}\"", ""), valid.replace("\"제목\"", "null"), valid.replace("\"내용\"", "1"),
                body(f.start, f.deadline, " "), body(f.start, f.deadline, "제\\n목"), body(f.start, f.deadline, "😀".repeat(51)),
                body(f.start, f.deadline, content = "가".repeat(2001)), body(f.deadline, f.deadline), body(f.deadline, f.start),
                body(f.start, clock.instant().minusSeconds(1)), valid.replace(f.start.toString(), "2035-01-01T00:00:00"),
            ).forEach { invalid ->
                edit(f, id, invalid).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            }
            jdbc.queryForObject("SELECT title FROM afterparties WHERE id=?", String::class.java, id) shouldBe "뒤풀이"
        }
    }
    given("trim 후 글자 수와 저장 시각 정밀도") {
        then("raw 제목과 내용이 최대 길이보다 길어도 trim 후 경계면 생성된다") {
            val f = fixture()
            val body = f.body(" " + "😀".repeat(50) + " ").replace("\"내용\"", "\" " + "가".repeat(2000) + " \"")
            val result = json(mvc.perform(post("/api/admin/generations/${f.generation}/afterparties")
                .header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated).andReturn().response.contentAsString)
            result["title"].asText().codePointCount(0, result["title"].asText().length) shouldBe 50
            result["content"].asText().length shouldBe 2000
        }
    }
    given("실제 계정 탈퇴") {
        then("탈퇴 API 이후 기존 토큰을 차단하고 관리자 대상·팀 집계에서 제외한다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            val token = f.people[0].second
            mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                .andExpect(status().isOk)
            mvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isNoContent)
            mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer $token"))
                .andExpect(status().isUnauthorized)
            mvc.perform(get("/api/admin/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.counts.totalCount").value(2))
                .andExpect(jsonPath("$.counts.attendingCount").value(0))
            jdbc.queryForObject("SELECT name FROM users WHERE id=?",String::class.java,f.people[0].first) shouldBe null
            jdbc.queryForObject("SELECT count(*) FROM afterparty_recipients WHERE afterparty_id=?",Int::class.java,id) shouldBe 3
        }
    }
    given("인증과 요청 검증") {
        then("앱 STAFF도 어드민 접근이 불가하고 잘못된 ID는 500으로 노출하지 않는다") {
            val f = fixture()
            val id = create(f)["afterpartyId"].asLong()
            mvc.perform(get("/api/afterparties")).andExpect(status().isUnauthorized)
            mvc.perform(get("/api/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isUnauthorized)
            mvc.perform(get("/api/admin/afterparties/$id").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people.last().second}"))
                .andExpect(status().isUnauthorized)
            listOf("-1","abc","9999999999999999999999").forEach { bad ->
                mvc.perform(get("/api/afterparties/$bad")).andExpect(status().isUnauthorized)
                mvc.perform(get("/api/afterparties/$bad").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            }
            mvc.perform(get("/api/admin/generations/999999999/afterparties").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("GENERATION_NOT_FOUND"))
            mvc.perform(get("/api/afterparties/999999999").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isNotFound)
        }
        then("입력 타입·역할·문자·날짜 경계를 고정 400 코드로 검증한다") {
            val f = fixture()
            val original = f.body()
            val invalids = listOf(
                "{}", "null", "[]", original.replace("\"뒤풀이\"","42"), original.replace("\"뒤풀이\"","null"),
                original.replace("\"뒤풀이\"","\" \""), original.replace("\"뒤풀이\"","\"${"😀".repeat(51)}\""),
                original.replace("\"내용\"","\"${"가".repeat(2001)}\""),
                original.replace("\"PLAYER\",\"STAFF\"","\"WITHDRAWN\""),
                original.replace("\"PLAYER\",\"STAFF\"","\"PLAYER\",\"PLAYER\""),
                original.replace("\"PLAYER\",\"STAFF\"","true"),
                original.replace(f.deadline.toString(),f.start.toString()),
                original.replace(f.deadline.toString(),clock.instant().toString()),
                original.replace(f.start.toString(),"+100000-01-01T00:00:00Z"),
                original.replace(f.start.toString(),"0000-01-01T00:00:00Z"),
                original.replace(f.start.toString(),"2035-01-01T00:00:00"),
            )
            invalids.forEach { body ->
                mvc.perform(post("/api/admin/generations/${f.generation}/afterparties").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            }
            val id = create(f)["afterpartyId"].asLong()
            listOf("{}","{\"response\":null}","{\"response\":1}","{\"response\":\"UNANSWERED\"}","{\"response\":\"attending\"}").forEach { body ->
                mvc.perform(put("/api/afterparties/$id/response").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest)
            }
        }
        then("목록과 명단을 20건으로 나누고 다른 필터·사용자의 커서를 거절한다") {
            val f = fixture(22)
            val id = create(f)["afterpartyId"].asLong()
            val path = "/api/admin/afterparties/$id/recipients"
            val first = json(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(20)).andReturn().response.contentAsString)
            val cursor = first["nextCursor"].asText()
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}").param("cursor",cursor))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(2))
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}").param("cursor",cursor).param("response","ATTENDING"))
                .andExpect(status().isBadRequest)
            jdbc.update("UPDATE afterparty_recipients SET response='ATTENDING',responded_at=? WHERE afterparty_id=?", java.sql.Timestamp.from(clock.instant()), id)
            val attendees = json(mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(20)).andReturn().response.contentAsString)
            val attendeeCursor = attendees["nextCursor"].asText()
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}").param("cursor",attendeeCursor))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(2))
            mvc.perform(get("/api/afterparties/$id/attendees").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}").param("cursor",attendeeCursor))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            val decode = String(Base64.getUrlDecoder().decode(cursor)).split('|')
            listOf("invalid", "a".repeat(513), Base64.getUrlEncoder().encodeToString("2|${decode[1]}|null|1".toByteArray()),
                Base64.getUrlEncoder().encodeToString("1|${decode[1]}|+999999999-12-31T23:59:59.999999999Z|1".toByteArray())).forEach { bad ->
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}").param("cursor",bad))
                    .andExpect(status().isBadRequest)
            }
        }
        then("저장소 실패는 SQL 내용을 노출하지 않고 503으로 매핑한다") {
            val f = fixture()
            jdbc.execute("""CREATE FUNCTION reject_afterparty_test() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'private-sql-detail'; END; $$""")
            jdbc.execute("CREATE TRIGGER reject_afterparty_test BEFORE INSERT ON afterparties FOR EACH ROW EXECUTE FUNCTION reject_afterparty_test()")
            try {
                mvc.perform(post("/api/admin/generations/${f.generation}/afterparties").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}")
                    .contentType(MediaType.APPLICATION_JSON).content(f.body()))
                    .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AFTERPARTY_UNAVAILABLE"))
                    .andExpect(jsonPath("$.message").value("뒤풀이 정보를 일시적으로 처리할 수 없습니다."))
            } finally {
                jdbc.execute("DROP TRIGGER reject_afterparty_test ON afterparties")
                jdbc.execute("DROP FUNCTION reject_afterparty_test()")
            }
        }
    }
})
private data class HttpFixture(val generation: Long, val staffToken: String, val people: List<Pair<Long,String>>, val start: Instant, val deadline: Instant) {
    fun body(title: String = "뒤풀이") = """{"title":"$title","content":"내용","startsAt":"$start","deadline":"$deadline","invitationRoles":["PLAYER","STAFF"]}"""
}
class AfterpartyHttpClock : Clock() {
    val time = AtomicReference(Instant.now())
    override fun instant(): Instant = time.get()
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
@TestConfiguration(proxyBeanMethods = false)
class AfterpartyAcceptanceConfiguration {
    @Bean @Primary fun afterpartyClock() = AfterpartyHttpClock()
}
