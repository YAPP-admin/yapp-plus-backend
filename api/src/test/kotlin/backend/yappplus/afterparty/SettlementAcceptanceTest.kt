package backend.yappplus.afterparty

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.afterparty.application.*
import backend.yappplus.auth.application.*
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
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest(classes=[YappplusApplication::class],properties=["yappplus.auth.token.access-ttl-seconds=86400"])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class,SettlementHttpConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class SettlementAcceptanceTest @Autowired constructor(
    mvc:MockMvc,jdbc:JdbcTemplate,users:UserPort,sessions:SessionPort,clock:SettlementHttpClock,
):BehaviorSpec({
    val mapper=JsonMapper.builder().build();val seq=AtomicInteger(82000)
    fun json(raw:String):JsonNode=mapper.readTree(raw)
    val fixtureTime = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)
    fun fixture(count: Int = 4, creatorResponse: AfterpartyResponse = AfterpartyResponse.ATTENDING,
        closeVoting: Boolean = true): HttpSettlementFixture {
        clock.time.set(fixtureTime)
        val n=seq.incrementAndGet();val date=LocalDate.of(3000,1,1).plusDays((n-82000L)*2)
        val generation=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'정산HTTP기수',?,?) RETURNING id",Long::class.java,n,date,date.plusDays(1))!!
        val login="settlement-http-$n"
        jdbc.update("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH')",login)
        val staffToken=json(mvc.perform(post("/api/admin/auth/sessions").contentType(MediaType.APPLICATION_JSON).content("""{"loginId":"$login","password":"test-password"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString)["accessToken"].asText()
        val people=(1..count).map{index->val x=seq.incrementAndGet();val user=users.create("정산HTTP회원$index","+8210${x}000",OidcIdentity(OidcProvider.GOOGLE,"settlement-http-$x",null))
            jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=now() WHERE user_id=?",user.id)
            val member=jdbc.queryForObject("SELECT id FROM members WHERE user_id=?",Long::class.java,user.id)!!
            jdbc.update("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,'PLAYER','PLAYER','SERVER',now(),now())",user.id,member,generation)
            user.id to sessions.issue(user.id,clock.instant()).accessToken
        }
        val start=clock.instant().plusSeconds(7200);val deadline=clock.instant().plusSeconds(3600)
        val afterparty=json(mvc.perform(post("/api/admin/generations/$generation/afterparties").header(HttpHeaders.AUTHORIZATION,"Bearer $staffToken")
            .contentType(MediaType.APPLICATION_JSON).content("""{"title":"정산할 뒤풀이","content":"내용","startsAt":"$start","deadline":"$deadline","invitationRoles":["PLAYER"]}"""))
            .andExpect(status().isCreated).andReturn().response.contentAsString)["afterpartyId"].asLong()
        people.forEachIndexed { index, (_, token) ->
            val response = if (index == 0) creatorResponse else AfterpartyResponse.ATTENDING
            if (response != AfterpartyResponse.UNANSWERED) {
                mvc.perform(put("/api/afterparties/$afterparty/response").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content("""{"response":"$response"}"""))
                    .andExpect(status().isOk)
            }
        }
        val recipients=people.map{jdbc.queryForObject("SELECT id FROM afterparty_recipients WHERE afterparty_id=? AND user_id=?",Long::class.java,afterparty,it.first)!!}
        if (closeVoting) clock.time.set(deadline)
        return HttpSettlementFixture(afterparty,people,recipients,staffToken, start, deadline)
    }
    fun create(f: HttpSettlementFixture, body: String = f.body()): JsonNode =
        json(mvc.perform(post("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andExpect(header().exists("Location"))
        .andReturn().response.contentAsString)
    fun reserveImage(f: HttpSettlementFixture): Long =
        json(mvc.perform(post("${f.base}/settlement-images/presign")
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.people.first().second}")
            .contentType(MediaType.APPLICATION_JSON).content(f.presignBody()))
            .andExpect(status().isOk).andReturn().response.contentAsString)["imageId"].asLong()

    fun reopenVoting(f: HttpSettlementFixture): Instant {
        val reopenedDeadline = f.deadline.plusSeconds(60)
        mvc.perform(patch("/api/admin/afterparties/${f.afterparty}").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.staffToken}")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"title":"정산할 뒤풀이","content":"내용","startsAt":"${f.start}","deadline":"$reopenedDeadline"}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.state").value("OPEN"))
        return reopenedDeadline
    }

    fun detailPath(f: HttpSettlementFixture, settlement: JsonNode): String =
        "${f.base}/settlements/${settlement["settlementId"].asLong()}"

    fun detail(path: String, token: String): JsonNode =
        json(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
            .andExpect(status().isOk).andReturn().response.contentAsString)

    given("실제정산HTTP와가짜금융암호화·S3"){
        then("정산 상세는 사진 없음과 첨부 순서를 보존하고 송금 상태와 조회 권한에 따라 사진을 제공한다") {
            val f = fixture()
            val owner = f.people.first().second
            val emptyPath = detailPath(f, create(f))
            detail(emptyPath, owner)["photos"].toList() shouldBe emptyList()

            val images = List(2) { reserveImage(f) }.reversed()
            val path = detailPath(f, create(f, f.body(images = images)))
            val first = detail(path, owner)
            val photos = first["photos"]
            first["paidCount"].asInt() shouldBe 0
            photos.map { it["imageId"].asLong() } shouldBe images
            photos.all { it["readUrl"].isTextual } shouldBe true

            val debtorTokens = f.people.drop(1).take(2).map { it.second }
            detail(path, debtorTokens.first())["photos"] shouldBe photos
            mvc.perform(get(path)).andExpect(status().isUnauthorized)
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer ${f.people.last().second}"))
                .andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("SETTLEMENT_NOT_FOUND"))
                .andExpect(jsonPath("$.photos").doesNotHaveJsonPath())

            debtorTokens.forEachIndexed { index, token ->
                mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                    .andExpect(status().isOk)
                val result = detail(path, owner)
                result["paidCount"].asInt() shouldBe index + 1
                result["photos"] shouldBe photos
            }
        }

        then("서명 URL 만료 후 상세 재조회로 갱신하고 사진 보관 만료 시 새 URL을 제공하지 않는다") {
            val f = fixture()
            val owner = f.people.first().second
            val image = reserveImage(f)
            val path = detailPath(f, create(f, f.body(images = listOf(image))))
            val now = clock.instant()
            val initial = detail(path, owner)["photos"].single()
            Instant.parse(initial["expiresAt"].asText()) shouldBe now.plusSeconds(300)
            Instant.parse(initial["retentionExpiresAt"].asText()) shouldBe now.atZone(ZoneOffset.UTC).plusMonths(6).toInstant()

            val afterUrlExpiry = now.plusSeconds(301)
            clock.time.set(afterUrlExpiry)
            val renewed = detail(path, owner)["photos"].single()
            renewed["imageId"].asLong() shouldBe image
            renewed["readUrl"].isTextual shouldBe true
            Instant.parse(renewed["expiresAt"].asText()) shouldBe afterUrlExpiry.plusSeconds(300)
            renewed["retentionExpiresAt"] shouldBe initial["retentionExpiresAt"]

            // 보관 기간이 하루 이내에 끝나는 사진을 재현해 같은 인증 세션에서 검증한다.
            val retentionEnd = afterUrlExpiry.plusSeconds(60)
            jdbc.update("UPDATE settlement_image_uploads SET registered_at=?, expires_at=? WHERE id=?",
                Timestamp.from(retentionEnd.atZone(ZoneOffset.UTC).minusMonths(6).toInstant()), Timestamp.from(retentionEnd), image)
            val nearExpiry = detail(path, owner)["photos"].single()
            Instant.parse(nearExpiry["expiresAt"].asText()) shouldBe retentionEnd

            clock.time.set(retentionEnd)
            val expired = detail(path, owner)["photos"].single()
            expired["imageId"].asLong() shouldBe image
            expired["readUrl"].isNull shouldBe true
            expired["expiresAt"].isNull shouldBe true
            Instant.parse(expired["retentionExpiresAt"].asText()) shouldBe retentionEnd
        }

        then("투표 마감 직전에는 신규 정산을 막고 마감 정각부터 목록과 상세에서 정산을 활성화한다") {
            val f = fixture(closeVoting = false)
            val auth = "Bearer ${f.people.first().second}"
            fun expectAvailability(open: Boolean, state: String) {
                mvc.perform(get(f.base).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk).andExpect(jsonPath("$.settlementOpen").value(open))
                    .andExpect(jsonPath("$.state").value(state))
                mvc.perform(get("/api/afterparties").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].settlementOpen").value(open))
                    .andExpect(jsonPath("$.items[0].state").value(state))
            }
            clock.time.set(f.deadline.minusNanos(1000))
            expectAvailability(false, "OPEN")
            listOf(
                get("${f.base}/settlement-participants"),
                post("${f.base}/settlement-images/presign").contentType(MediaType.APPLICATION_JSON).content(f.presignBody()),
                post("${f.base}/settlements").contentType(MediaType.APPLICATION_JSON).content(f.body()),
            ).forEach { request ->
                mvc.perform(request.header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("SETTLEMENT_VOTING_OPEN"))
            }
            clock.time.set(f.deadline)
            expectAvailability(true, "CLOSED")
            mvc.perform(get("${f.base}/settlement-participants").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
            create(f, f.body(images = listOf(reserveImage(f))))

            clock.time.set(f.start)
            expectAvailability(true, "ENDED")
        }

        AfterpartyResponse.entries.forEach { response ->
            then("$response 작성자는 조사 마감 후 후보를 조회하고 사진이 첨부된 정산을 생성하며 참석 응답을 유지한다") {
                val f = fixture(creatorResponse = response)
                val auth = "Bearer ${f.people.first().second}"
                mvc.perform(put("${f.base}/response").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content("""{"response":"ATTENDING"}"""))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("AFTERPARTY_VOTING_CLOSED"))
                mvc.perform(get("${f.base}/settlement-participants").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[?(@.userId == ${f.people[1].first})]").isNotEmpty)

                val image = json(mvc.perform(post("${f.base}/settlement-images/presign").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(f.presignBody()))
                    .andExpect(status().isOk).andReturn().response.contentAsString)["imageId"].asLong()
                mvc.perform(post("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(f.body(images = listOf(image))))
                    .andExpect(status().isCreated).andExpect(header().exists("Location"))
                    .andExpect(jsonPath("$.photos[0].imageId").value(image))
                    .andExpect(jsonPath("$.photos[0].readUrl").isString)
                mvc.perform(get(f.base).header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk).andExpect(jsonPath("$.response").value(response.name))
            }
        }
        then("신규 정산 후보 조회와 사진 예약 및 생성은 인증과 뒤풀이 초대를 요구한다") {
            val f = fixture()
            val uninvited = fixture()
            val requests = listOf(
                get("${f.base}/settlement-participants"),
                post("${f.base}/settlement-images/presign").contentType(MediaType.APPLICATION_JSON).content(f.presignBody()),
                post("${f.base}/settlements").contentType(MediaType.APPLICATION_JSON).content(f.body()),
            )
            requests.forEach { request ->
                mvc.perform(request).andExpect(status().isUnauthorized)
                mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer ${uninvited.people.first().second}"))
                    .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("SETTLEMENT_NOT_FOUND"))
            }
        }
        then("커서 없이 정산 후보를 조회하면 본인을 제외한 20명 초과 후보를 ID순으로 전부 반환한다") {
            val f = fixture(count = 24)
            val result = json(mvc.perform(get("${f.base}/settlement-participants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.people.first().second}"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            val items = result["items"].toList()
            items.map { it["userId"].asLong() }.let { it shouldBe it.sorted() }
            items.filter { it["userId"].asLong() in f.people.map { person -> person.first } }
                .map { it["recipientId"].asLong() } shouldBe f.recipients.drop(1)
            result["nextCursor"].isNull shouldBe true
        }

        then("정산 후보는 모든 유효 소속 기수 ID를 반환하고 송금 상태 명단의 계약은 유지한다") {
            val f = fixture()
            val other = fixture()
            val withdrawn = fixture()
            fun generation(fixture: HttpSettlementFixture): Long = jdbc.queryForObject(
                "SELECT generation_id FROM afterparties WHERE id=?",
                Long::class.java, fixture.afterparty,
            )!!
            val ownGeneration = generation(f)
            val otherGeneration = generation(other)
            val withdrawnGeneration = generation(withdrawn)
            val userId = f.people[1].first
            val memberId = jdbc.queryForObject("SELECT id FROM members WHERE user_id=?", Long::class.java, userId)!!
            listOf(otherGeneration to "OB", withdrawnGeneration to "WITHDRAWN").forEach { (generationId, status) ->
                jdbc.update(
                    """INSERT INTO memberships(user_id, member_id, generation_id, joined_as, status, position,
                                                joined_at, status_changed_at, withdrawn_at)
                       VALUES (?,?,?,'PLAYER',?,'WEB',now(),now(),?)""",
                    userId, memberId, generationId, status,
                    if (status == "WITHDRAWN") java.sql.Timestamp.from(clock.instant()) else null,
                )
            }
            val ownerAuth = "Bearer ${f.people.first().second}"
            val base = "${f.base}/settlement-participants"
            val settlementId = create(f)["settlementId"].asLong()
            val requests = listOf(
                get(base),
                get(base).param("settlementId", settlementId.toString()),
                get(base).param("cursor", SettlementCursor.encode(null, f.recipients.first(),
                    "settlement-candidates:${f.afterparty}:${f.people.first().first}:null")!!),
            )
            requests.forEach { request ->
                val items = json(mvc.perform(request.header(HttpHeaders.AUTHORIZATION, ownerAuth))
                    .andExpect(status().isOk).andReturn().response.contentAsString)["items"]
                val multi = items.single { it["userId"].asLong() == userId }
                multi["generationIds"].map { it.asLong() } shouldBe listOf(ownGeneration, otherGeneration).sorted()
                multi["position"].asText() shouldBe "SERVER"
                val single = items.single { it["userId"].asLong() == f.people[2].first }
                single["generationIds"].map { it.asLong() } shouldBe listOf(ownGeneration)
            }

            mvc.perform(get("${f.base}/settlements/$settlementId/recipients")
                .param("paymentStatus", "UNPAID").header(HttpHeaders.AUTHORIZATION, ownerAuth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].generationIds").doesNotHaveJsonPath())
        }

        then("타 기수의 미초대 승인 회원에게 정산 접근과 본인 송금을 허용하고 승인 대기 회원은 후보에서 제외한다") {
            val f = fixture()
            val other = fixture()
            val target = other.people[0]
            val pending = users.create("승인대기", "+821099998877", OidcIdentity(OidcProvider.GOOGLE, "settlement-pending", null))
            val ownerAuth = "Bearer ${f.people[0].second}"
            val targetAuth = "Bearer ${target.second}"
            val candidates = json(mvc.perform(get("${f.base}/settlement-participants").header(HttpHeaders.AUTHORIZATION, ownerAuth))
                .andExpect(status().isOk).andReturn().response.contentAsString)["items"]
            candidates.single { it["userId"].asLong() == target.first }["recipientId"].isNull shouldBe true
            candidates.none { it["userId"].asLong() == pending.id } shouldBe true

            val body = f.body(ids = emptyList()).replace("\"recipientIds\":[]", "\"recipientUserIds\":[${target.first}]")
            val created = json(mvc.perform(post("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION, ownerAuth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated)
                .andReturn().response.contentAsString)
            created["recipientUserIds"].single().asLong() shouldBe target.first
            val path = "${f.base}/settlements/${created["settlementId"].asLong()}"
            mvc.perform(get("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION, targetAuth))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(1))
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, targetAuth))
                .andExpect(status().isOk).andExpect(jsonPath("$.accountNumber").value("001-234"))
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer ${other.people[1].second}"))
                .andExpect(status().isNotFound)
            mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION, targetAuth)
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.paymentStatus").value("PAID"))
        }

        then("COM-01·COM-02·MEM-05 정산용 목록은 조사 대상 여부를 구분하고 정산 조회 권한을 적용한다") {
            val f = fixture(creatorResponse = AfterpartyResponse.UNANSWERED)
            val other = fixture()
            val (targetId, targetToken) = other.people.first()
            val ownerToken = f.people.first().second
            val invitedToken = f.people.last().second
            val retainedUserId = f.people[1].first
            val body = f.body(ids = emptyList())
                .replace("\"recipientIds\":[]", "\"recipientUserIds\":[$retainedUserId,$targetId]")
            val settlementId = create(f, body)["settlementId"].asLong()
            val path = "${f.base}/settlements/$settlementId"

            fun parties(token: String, scope: String? = "SETTLEMENT", filter: String = "ALL"): List<Long> {
                val request = get("/api/afterparties").header(HttpHeaders.AUTHORIZATION, "Bearer $token").param("filter", filter)
                scope?.let { request.param("scope", it) }
                return json(mvc.perform(request).andExpect(status().isOk).andReturn().response.contentAsString)
                    .get("items").map { it["afterpartyId"].asLong() }
            }

            parties(targetToken, scope = null) shouldBe listOf(other.afterparty)
            parties(invitedToken, scope = null) shouldBe listOf(f.afterparty)
            parties(invitedToken) shouldBe emptyList()
            parties(ownerToken) shouldBe listOf(f.afterparty)
            fun settlementListResponse(token: String): JsonNode {
                val result = mvc.perform(get("/api/afterparties").param("scope", "SETTLEMENT")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isOk).andReturn().response.contentAsString
                return json(result)["items"].single().path("response")
            }

            settlementListResponse(ownerToken).asText() shouldBe "UNANSWERED"
            settlementListResponse(targetToken).isNull shouldBe true
            val reopenedDeadline = reopenVoting(f)
            parties(targetToken, filter = "OPEN") shouldBe listOf(f.afterparty)
            parties(targetToken, filter = "CLOSED") shouldBe emptyList()
            mvc.perform(get("${f.base}/settlement-participants").header(HttpHeaders.AUTHORIZATION, "Bearer $ownerToken"))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SETTLEMENT_VOTING_OPEN"))
            mvc.perform(get("${f.base}/settlement-participants").param("settlementId", settlementId.toString())
                .header(HttpHeaders.AUTHORIZATION, "Bearer $ownerToken")).andExpect(status().isOk)
            mvc.perform(post("${f.base}/settlement-images/presign").header(HttpHeaders.AUTHORIZATION, "Bearer $ownerToken")
                .contentType(MediaType.APPLICATION_JSON)
                .content(f.presignBody(settlementId)))
                .andExpect(status().isOk)
            mvc.perform(get(f.base).header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isNotFound)

            val start = jdbc.queryForObject("SELECT starts_at FROM afterparties WHERE id=?", java.sql.Timestamp::class.java, f.afterparty)!!
            val legacyCursor = requireNotNull(
                AfterpartyCursor.list(AfterpartyListAnchor(start.toInstant(), f.afterparty), "app-list:$targetId:ALL"),
            )
            mvc.perform(get("/api/afterparties").param("scope", "SETTLEMENT").param("cursor", legacyCursor)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))
            mvc.perform(get("/api/afterparties").param("cursor", legacyCursor)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isOk)
            mvc.perform(get("/api/afterparties").param("scope", "UNKNOWN")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_AFTERPARTY_REQUEST"))

            mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $ownerToken").contentType(MediaType.APPLICATION_JSON)
                .content(f.body(revision = 0, ids = emptyList())
                    .replace("\"recipientIds\":[]", "\"recipientUserIds\":[$retainedUserId]")))
                .andExpect(status().isOk)
            parties(targetToken) shouldBe emptyList()
            mvc.perform(get("${f.base}/settlements").param("all", "true").header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isNotFound)

            clock.time.set(reopenedDeadline)
            val paidPath = "${f.base}/settlements/${create(f, body)["settlementId"].asLong()}"
            mvc.perform(put("$paidPath/payment").header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken")
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                .andExpect(status().isOk)
            parties(ownerToken) shouldBe listOf(f.afterparty)
            parties(targetToken) shouldBe listOf(f.afterparty)
            mvc.perform(get("${f.base}/settlements").param("all", "true").header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].paymentStatus").value("PAID"))
            clock.time.set(clock.instant().plusSeconds(7201))
            parties(targetToken, filter = "CLOSED") shouldBe listOf(f.afterparty)

            mvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer $ownerToken"))
                .andExpect(status().isNoContent)
            parties(targetToken) shouldBe emptyList()
            mvc.perform(get("${f.base}/settlements").param("all", "true").header(HttpHeaders.AUTHORIZATION, "Bearer $targetToken"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
        }

        then("독립금액저장·본인목록·계좌조회·정산자권한·본인납부를구분한다"){
            val f=fixture();val created=create(f);val id=created["settlementId"].asLong();val path="${f.base}/settlements/$id"
            created["totalAmount"].asLong() shouldBe 1L
            created["perPersonAmount"].asLong() shouldBe 100L
            created["isMe"].asBoolean() shouldBe true
            mvc.perform(get("${f.base}/settlement-participants").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].isMe").value(false))
                .andExpect(jsonPath("$.items[?(@.userId == ${f.people[1].first})].recipientId").isNotEmpty)
            mvc.perform(get("$path/recipients").param("paymentStatus","UNPAID").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].isMe").value(false))
                .andExpect(jsonPath("$.items[0].paymentStatus").value("UNPAID"))

            mvc.perform(get("$path/summary").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.expectedReceivableAmount").value(200))
                .andExpect(jsonPath("$.debtorCount").value(2))
            mvc.perform(get("$path").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.accountNumber").value("001-234"))
                .andExpect(jsonPath("$.myAmount").value(100)).andExpect(jsonPath("$.isMe").value(false))
            mvc.perform(get("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[3].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[3].second}"))
                .andExpect(status().isNotFound)
            mvc.perform(get("$path/summary").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("SETTLEMENT_FORBIDDEN"))
            mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                .andExpect(status().isForbidden)
            val payment=json(mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            payment["paymentStatus"].asText() shouldBe "PAID"
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.statusChangedAt").value(payment["statusChangedAt"].asText()))
            val creatorDetail = json(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            creatorDetail.path("statusChangedAt").isNull shouldBe true
            mvc.perform(get("$path/recipients").param("paymentStatus","PAID").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(1))
            mvc.perform(get("/api/users/me/notifications").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items[0].type").value("SETTLEMENT"))
                .andExpect(jsonPath("$.items[0].settlementId").value(id))
                .andExpect(jsonPath("$.items[0].afterpartyId").value(f.afterparty))
                .andExpect(jsonPath("$.items[0].navigationTarget").value("SETTLEMENT"))
        }
        then("납부자가있어도동일PUT와사진변경은가능하고금융변경만409다"){
            val f=fixture();val id=create(f)["settlementId"].asLong();val path="${f.base}/settlements/$id"
            mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}""" )).andExpect(status().isOk)
            mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}").contentType(MediaType.APPLICATION_JSON)
                .content(f.body(revision=0))).andExpect(status().isOk).andExpect(jsonPath("$.revision").value(0))
            mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}").contentType(MediaType.APPLICATION_JSON)
                .content(f.body(revision=0,perPerson=200))).andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("SETTLEMENT_FINANCIAL_EDIT_LOCKED"))
            val checksum=Base64.getEncoder().encodeToString(ByteArray(32))
            val image=json(mvc.perform(post("${f.base}/settlement-images/presign").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"filename":"bill.png","contentType":"image/png","sizeBytes":8,"checksumSha256":"$checksum","settlementId":$id}"""))
                .andExpect(status().isOk).andReturn().response.contentAsString)["imageId"].asLong()
            mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}").contentType(MediaType.APPLICATION_JSON)
                .content(f.body(revision=0,images=listOf(image)))).andExpect(status().isOk)
                .andExpect(jsonPath("$.revision").value(1)).andExpect(jsonPath("$.photos[0].readUrl").isString)
            mvc.perform(get("$path/edit").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isForbidden)
        }
        then("한대상탈퇴후나머지가PAID여도현재명단사진PUT를금융변경으로오판하지않는다"){
            val f=fixture();val id=create(f)["settlementId"].asLong();val path="${f.base}/settlements/$id"
            mvc.perform(put("$path/payment").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[2].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}""" )).andExpect(status().isOk)
            mvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isNoContent)
            val current=json(mvc.perform(get("$path/edit").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.debtorCount").value(1)).andReturn().response.contentAsString)
            mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}").contentType(MediaType.APPLICATION_JSON)
                .content(f.body(revision=current["revision"].asLong(),ids=listOf(f.recipients[2]))))
                .andExpect(status().isOk).andExpect(jsonPath("$.debtorCount").value(1))
            mvc.perform(delete("/api/users/me").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isNoContent)
            jdbc.queryForObject("SELECT encrypted_account_payload FROM afterparty_settlements WHERE id=?",ByteArray::class.java,id) shouldBe null
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[2].second}"))
                .andExpect(status().isNotFound)
            jdbc.queryForList("SELECT content FROM notification_jobs WHERE settlement_id=?",String::class.java,id).all{it=="탈퇴한 사용자의 정산입니다."} shouldBe true
        }
        then("불참으로 바꾼 뒤에도 기존 정산의 후보 조회, 사진 예약, 수정 원본 조회는 작성자에게만 허용한다"){
            val f=fixture();val id=create(f)["settlementId"].asLong();val path="${f.base}/settlements/$id"
            reopenVoting(f)
            mvc.perform(put("${f.base}/response").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"response":"NOT_ATTENDING"}""" )).andExpect(status().isOk)
            mvc.perform(get("${f.base}/settlement-participants").param("settlementId",id.toString())
                .header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.nextCursor").isEmpty)
            mvc.perform(get("$path/edit").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isOk)
            val ownerAuth = "Bearer ${f.people[0].second}"
            val debtorAuth = "Bearer ${f.people[1].second}"
            mvc.perform(post("${f.base}/settlement-images/presign").header(HttpHeaders.AUTHORIZATION, ownerAuth)
                .contentType(MediaType.APPLICATION_JSON).content(f.presignBody(id)))
                .andExpect(status().isOk)
            mvc.perform(post("${f.base}/settlement-images/presign").header(HttpHeaders.AUTHORIZATION, debtorAuth)
                .contentType(MediaType.APPLICATION_JSON).content(f.presignBody(id)))
                .andExpect(status().isNotFound)
            mvc.perform(get("${f.base}/settlement-participants").param("settlementId", id.toString())
                .header(HttpHeaders.AUTHORIZATION, debtorAuth)).andExpect(status().isForbidden)
            mvc.perform(get("$path/edit").header(HttpHeaders.AUTHORIZATION, debtorAuth)).andExpect(status().isForbidden)
        }
        then("전체 정산 목록은 20건을 넘어도 본인 관여 건의 순서와 송금 상태를 보존한다") {
            val f = fixture()
            val other = fixture()
            val path = "${f.base}/settlements"
            val viewerAuth = "Bearer ${f.people[1].second}"
            val ownerAuth = "Bearer ${f.people[0].second}"
            val debtorIds = (1L..21L).map { index ->
                json(mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, ownerAuth)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(f.body(perPerson = index * 100, ids = listOf(f.recipients[1]))))
                    .andExpect(status().isCreated).andReturn().response.contentAsString)["settlementId"].asLong()
            }
            val ownedId = json(mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, viewerAuth)
                .contentType(MediaType.APPLICATION_JSON).content(f.body(ids = listOf(f.recipients[0]))))
                .andExpect(status().isCreated).andReturn().response.contentAsString)["settlementId"].asLong()
            mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, ownerAuth)
                .contentType(MediaType.APPLICATION_JSON).content(f.body(ids = listOf(f.recipients[2]))))
                .andExpect(status().isCreated)
            mvc.perform(put("$path/${debtorIds.first()}/payment").header(HttpHeaders.AUTHORIZATION, viewerAuth)
                .contentType(MediaType.APPLICATION_JSON).content("""{"paymentStatus":"PAID"}"""))
                .andExpect(status().isOk)

            val first = json(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, viewerAuth))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            first["items"].size() shouldBe 20
            val cursor = first["nextCursor"].asText()
            val second = json(mvc.perform(get(path).param("all", "false").param("cursor", cursor)
                .header(HttpHeaders.AUTHORIZATION, viewerAuth))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            second["nextCursor"].isNull shouldBe true
            val all = json(mvc.perform(get(path).param("all", "true").header(HttpHeaders.AUTHORIZATION, viewerAuth))
                .andExpect(status().isOk).andReturn().response.contentAsString)
            all["nextCursor"].isNull shouldBe true
            val items = all["items"].toList()
            items shouldBe (first["items"].toList() + second["items"].toList())
            items.map { it["settlementId"].asLong() } shouldBe (listOf(ownedId) + debtorIds.reversed())
            items.first()["myAmount"].asLong() shouldBe 0L
            items.first()["paymentStatus"].isNull shouldBe true
            items[1]["myAmount"].asLong() shouldBe 2100L
            items[1]["paymentStatus"].asText() shouldBe "UNPAID"
            items.last()["myAmount"].asLong() shouldBe 100L
            items.last()["paymentStatus"].asText() shouldBe "PAID"

            mvc.perform(get(path).param("all", "true").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.people[3].second}"))
                .andExpect(status().isOk).andExpect(jsonPath("$.items").isEmpty)
                .andExpect(jsonPath("$.nextCursor").hasJsonPath()).andExpect(jsonPath("$.nextCursor").doesNotExist())
            mvc.perform(get(path).param("all", "true").header(HttpHeaders.AUTHORIZATION, "Bearer ${other.people.first().second}"))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("SETTLEMENT_NOT_FOUND"))
            mvc.perform(get(path).param("all", "true")).andExpect(status().isUnauthorized)
            mvc.perform(get(path).param("all", "true").param("cursor", cursor).header(HttpHeaders.AUTHORIZATION, viewerAuth))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_SETTLEMENT_REQUEST"))
            mvc.perform(get(path).param("all", "invalid").header(HttpHeaders.AUTHORIZATION, viewerAuth))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_SETTLEMENT_REQUEST"))
        }
        then("정수범위·계좌문자열·enum·부모ID·인증오류를정해진코드로처리한다"){
            val f=fixture();val original=f.body()
            listOf(original.replace("\"001-234\"","1234"),original.replace("\"HANA\"","\"UNKNOWN\""),
                original.replace("\"totalAmount\":1","\"totalAmount\":0"),original.replace("\"totalAmount\":1","\"totalAmount\":9223372036854775808"),
                original.replace("\"perPersonAmount\":100","\"perPersonAmount\":9223372036854775807"),"{}","[]").forEach{body->
                mvc.perform(post("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_SETTLEMENT_REQUEST"))
            }
            mvc.perform(get("${f.base}/settlements")).andExpect(status().isUnauthorized)
            mvc.perform(get("${f.base}/settlements").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.staffToken}"))
                .andExpect(status().isUnauthorized)
            mvc.perform(get("/api/afterparties/abc/settlements").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[0].second}"))
                .andExpect(status().isBadRequest)
            val id=create(f)["settlementId"].asLong()
            mvc.perform(get("/api/afterparties/999999999/settlements/$id").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.people[1].second}"))
                .andExpect(status().isNotFound)
        }
    }
})
private data class HttpSettlementFixture(val afterparty:Long,val people:List<Pair<Long,String>>,val recipients:List<Long>,val staffToken:String, val start: Instant, val deadline: Instant){
    val base get()="/api/afterparties/$afterparty"
    fun presignBody(settlementId: Long? = null): String {
        val checksum = Base64.getEncoder().encodeToString(ByteArray(32))
        val settlement = settlementId?.let { ""","settlementId":$it""" }.orEmpty()
        return """{"filename":"bill.png","contentType":"image/png","sizeBytes":8,"checksumSha256":"$checksum"$settlement}"""
    }
    fun body(revision:Long?=null,perPerson:Long=100,ids:List<Long> = recipients.drop(1).take(2),images:List<Long> = emptyList())=
        """{"bank":"HANA","accountNumber":"001-234","accountHolder":"테스트예금주","totalAmount":1,"perPersonAmount":$perPerson,"recipientIds":[${ids.joinToString(",")}],"imageIds":[${images.joinToString(",")}]${revision?.let{",\"expectedRevision\":$it"}?:""}}"""
}
internal class SettlementHttpClock:Clock(){val time=AtomicReference(Instant.now());override fun instant()=time.get();override fun getZone():ZoneId=ZoneOffset.UTC;override fun withZone(zone:ZoneId):Clock=this}
@TestConfiguration(proxyBeanMethods=false)
internal class SettlementHttpConfiguration{
    @Bean @Primary fun clock()=SettlementHttpClock()
    @Bean @Primary fun accountCipher():SettlementAccountCipherPort=object:SettlementAccountCipherPort{
        override fun encrypt(account:SettlementAccount,scope:SettlementAccountScope)= "${scope.ownerUserId}|${scope.afterpartyId}|${account.number}|${account.holder}".toByteArray().map{(it.toInt() xor 0x5a).toByte()}.toByteArray()
        override fun decrypt(encrypted:ByteArray,scope:SettlementAccountScope):SettlementAccount{val p=String(encrypted.map{(it.toInt() xor 0x5a).toByte()}.toByteArray()).split('|');check(p[0]==scope.ownerUserId.toString()&&p[1]==scope.afterpartyId.toString());return SettlementAccount(p[2],p[3])}
    }
    @Bean @Primary fun storage():SettlementImageStoragePort=object:SettlementImageStoragePort{
        private val metadata=mutableMapOf<String,SettlementImageMetadata>()
        override fun presignPut(key:String,contentType:String,checksum:String,ttl:Duration):Pair<String,Map<String,String>>{metadata[key]=SettlementImageMetadata(contentType,8,checksum,"v1");return "https://upload.example.test/$key" to emptyMap()}
        override fun inspect(key:String)=metadata.getValue(key)
        override fun prefix(key:String,versionId:String)=listOf(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a).map(Int::toByte).toByteArray()
        override fun presignGet(key:String,versionId:String,ttl:Duration)="https://read.example.test/$key?version=$versionId"
        override fun deleteVersions(key:String){metadata.remove(key)}
    }
}
