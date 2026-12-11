package backend.yappplus.attendance

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.user.OidcProvider
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class CurrentWeekAttendanceReportAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val users: UserPort,
    private val sessions: SessionPort,
    private val transactions: PlatformTransactionManager,
    private val json: ObjectMapper,
    private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    val zone = ZoneId.of("Asia/Seoul")
    val path = "/api/attendance-reports/current-week"
    var generation = 0L
    var session = 0L
    var nextSession = 0L
    val userIds = mutableListOf<Long>()
    val memberships = mutableListOf<Long>()
    val tokens = mutableListOf<String>()

    beforeSpec {
        val today = LocalDate.now(zone)
        val starts = today.plusDays(1).atTime(13, 0).atZone(zone).toInstant()
        generation = jdbc.queryForObject(
            "INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99461,'보고 조회 검증',?,?) RETURNING id",
            Long::class.java, today.minusDays(7), today.plusDays(14),
        )!!
        repeat(2) { index ->
            val user = users.create("조회 회원 $index", "+82109944610$index", OidcIdentity(OidcProvider.KAKAO, "report-query-${UUID.randomUUID()}", null)).id
            userIds += user
            jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=CURRENT_TIMESTAMP WHERE user_id=?", user)
            memberships += jdbc.queryForObject(
                "INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at) SELECT user_id,id,?,'PLAYER','PLAYER',now(),now() FROM members WHERE user_id=? RETURNING id",
                Long::class.java, generation, user,
            )!!
            tokens += sessions.issue(user, Instant.now()).accessToken
        }
        session = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'조회 대상','TEAM',?,?) RETURNING id",
            Long::class.java, generation, Timestamp.from(starts), Timestamp.from(starts.plusSeconds(10800)),
        )!!
        nextSession = jdbc.queryForObject(
            "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'다음 세션','TEAM',?,?) RETURNING id",
            Long::class.java, generation, Timestamp.from(starts.plusSeconds(86400)), Timestamp.from(starts.plusSeconds(97200)),
        )!!
    }
    afterSpec {
        memberships.forEach { membership ->
            jdbc.update("DELETE FROM attendance_event_log WHERE membership_id=?", membership)
            jdbc.update("DELETE FROM attendance_report_submissions WHERE membership_id=?", membership)
            jdbc.update("DELETE FROM attendance_records WHERE membership_id=?", membership)
            jdbc.update("DELETE FROM memberships WHERE id=?", membership)
        }
        userIds.forEach { user ->
            jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
            jdbc.update("DELETE FROM members WHERE user_id=?", user)
            jdbc.update("DELETE FROM users WHERE id=?", user)
        }
        jdbc.update("DELETE FROM sessions WHERE generation_id=?", generation)
        jdbc.update("DELETE FROM generations WHERE id=?", generation)
    }
    fun isolated(block: () -> Unit) {
        TransactionTemplate(transactions).executeWithoutResult { tx ->
            try { block() } finally { tx.setRollbackOnly() }
        }
    }
    fun query(index: Int = 0) = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[index]}"))
    fun report(type: String, reason: String?, at: Instant, target: Long = session, member: Long = memberships[0]) {
        jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason,submitted_at) VALUES (?,?,?,?,?,?)",
            generation, target, member, type, reason, Timestamp.from(at))
    }
    fun snapshot() = listOf(
        jdbc.queryForList("SELECT * FROM attendance_report_submissions WHERE generation_id=? ORDER BY id", generation),
        jdbc.queryForList("SELECT * FROM attendance_event_log WHERE membership_id IN (?,?) ORDER BY id", memberships[0], memberships[1]),
        jdbc.queryForList("SELECT * FROM attendance_records WHERE membership_id IN (?,?) ORDER BY id", memberships[0], memberships[1]),
        jdbc.queryForList("SELECT * FROM sessions WHERE generation_id=? ORDER BY id", generation),
    )

    given("승인된 현재 기수 PLAYER의 홈 선택 세션 보고 조회") {
        then("보고가 없으면 전체 키를 생략하지 않고 null 및 빈 배열로 반환한다") {
            isolated {
                val before = snapshot()
                query().andExpect(status().isOk).andExpect(content().json("""{"type":null,"reason":null}"""))
                val body = json.readTree(query().andReturn().response.contentAsString)
                body.has("type") shouldBe true
                body.has("reason") shouldBe true
                body.size() shouldBe 5
                body.path("reportId").isNull shouldBe true
                body.path("submittedAt").isNull shouldBe true
                body.path("types").isArray shouldBe true
                body.path("types").size() shouldBe 0
                snapshot() shouldBe before
            }
        }
        then("홈과 POST가 선택한 세션의 보고를 조회하고 다른 회원과 다음 세션의 보고를 섞지 않는다") {
            isolated {
                mvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[0]}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(session))
                mvc.perform(post("/api/attendance-reports").header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[0]}")
                    .contentType("application/json").content("""{"type":"LATE","reason":" 사전 사유 "}"""))
                    .andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(session))
                report("ABSENT", "타 회원", Instant.now().plusSeconds(1), member = memberships[1])
                report("EARLY_LEAVE", "다른 세션", Instant.now().plusSeconds(2), target = nextSession)
                val before = snapshot()
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("LATE"))
                    .andExpect(jsonPath("$.reason").value(" 사전 사유 "))
                query(1).andExpect(status().isOk).andExpect(jsonPath("$.type").value("ABSENT"))
                    .andExpect(jsonPath("$.reason").value("타 회원"))
                snapshot() shouldBe before
            }
        }
        then("복수 보고 HTTP 등록은 두 사건 이력을 저장하고 같은 세션 재등록은 409다") {
            isolated {
                fun submit(body: String) = mvc.perform(post("/api/attendance-reports")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[0]}")
                    .contentType("application/json").content(body))
                submit("""{"types":["LATE","ABSENT"],"reason":"공통 사유"}""")
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REPORT"))
                val response = submit("""{"types":["LATE","EARLY_LEAVE"],"reason":"공통 사유"}""")
                    .andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(session))
                    .andReturn().response.contentAsString
                val reportId = json.readTree(response).path("reportId").asLong()
                check(reportId > 0)
                val counts = jdbc.queryForObject(
                    "SELECT count(*) FROM attendance_report_submissions WHERE bundle_id = ?",
                    Long::class.java, reportId,
                )
                counts shouldBe 2L
                val eventCount = jdbc.queryForObject(
                    """SELECT count(*) FROM attendance_event_log e JOIN attendance_report_submissions s
                       ON s.id = e.report_submission_id WHERE s.bundle_id = ? AND e.event_type = 'REPORT_SUBMITTED'""",
                    Long::class.java, reportId,
                )
                eventCount shouldBe 2L
                val before = snapshot()
                submit("""{"type":"ABSENT","reason":"재등록 사유"}""").andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_ALREADY_EXISTS"))
                snapshot() shouldBe before
            }
        }
        then("종류 전체에서 제출 시각이 최신인 보고를 고르고 같은 시각이면 큰 id를 고른다") {
            isolated {
                val at = Instant.now().minusSeconds(300)
                report("ABSENT", "먼저 제출", at)
                report("LATE", "동시각 최신", at)
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("LATE"))
                    .andExpect(jsonPath("$.reason").value("동시각 최신"))
                report("EARLY_LEAVE", "시간 우선", at.plusSeconds(1))
                report("ABSENT", "큰 ID 과거", at.minusSeconds(1))
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("EARLY_LEAVE"))
                    .andExpect(jsonPath("$.reason").value("시간 우선"))
            }
        }
        then("과거 두 지각 타입을 LATE로 정규화하고 nullable 사유를 그대로 반환한다") {
            isolated {
                listOf("ONE_HOUR_LATE", "THREE_HOUR_LATE").forEachIndexed { index, type ->
                    report(type, null, Instant.now().plusSeconds(index.toLong()))
                    query().andExpect(status().isOk).andExpect(content().json("""{"type":"LATE","reason":null}"""))
                }
            }
        }
        then("시작·조기 마감·당일 종료 후에도 보고를 조회하며 이력과 출결을 바꾸지 않는다") {
            isolated {
                report("ABSENT", "조회 유지", Instant.now().minusSeconds(600))
                jdbc.update("UPDATE sessions SET attendance_closed_at=CURRENT_TIMESTAMP WHERE id=?", session)
                val earlyClosed = snapshot()
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("ABSENT"))
                snapshot() shouldBe earlyClosed
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?", session)
                val today = LocalDate.now(zone).atStartOfDay(zone).toInstant()
                // A session starting at today's midnight remains today's home target at every test execution time.
                jdbc.update("UPDATE sessions SET starts_at=?,ends_at=? WHERE id=?", Timestamp.from(today), Timestamp.from(today.plusSeconds(86400)), session)
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("ABSENT"))
                jdbc.update("UPDATE sessions SET attendance_closed_at=CURRENT_TIMESTAMP WHERE id=?", session)
                val closed = snapshot()
                query().andExpect(status().isOk).andExpect(jsonPath("$.reason").value("조회 유지"))
                snapshot() shouldBe closed
                jdbc.update("UPDATE sessions SET ends_at=? WHERE id=?", Timestamp.from(today.plusNanos(1000)), session)
                val ended = snapshot()
                mvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[0]}"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(session))
                query().andExpect(status().isOk).andExpect(jsonPath("$.type").value("ABSENT"))
                snapshot() shouldBe ended
            }
        }
        then("인증 없음은 401이고 미승인 회원과 현재 기수 비PLAYER는 각각 403으로 차단한다") {
            mvc.perform(get(path)).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            isolated {
                jdbc.update("UPDATE members SET review_status='PENDING',review_source=NULL,role=NULL,reviewed_at=NULL WHERE user_id=?", userIds[0])
                query().andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            }
            isolated {
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", memberships[0])
                query().andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_NOT_ELIGIBLE"))
            }
        }
        then("현재 기수나 대상 세션이 없으면 미제출 응답 대신 기존 404를 반환한다") {
            isolated {
                jdbc.update("UPDATE sessions SET deleted_at=CURRENT_TIMESTAMP WHERE generation_id=?", generation)
                query().andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("ATTENDANCE_SESSION_NOT_FOUND"))
            }
            isolated {
                jdbc.update("UPDATE generations SET activity_ended_at=activity_started_at WHERE id=?", generation)
                query().andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("ATTENDANCE_SESSION_NOT_FOUND"))
            }
        }
        then("활동 기수 중복이면 PLAYER 검사 전 기존 409를 반환한다") {
            isolated {
                jdbc.execute("ALTER TABLE generations DROP CONSTRAINT ex_generations_activity_period_overlap")
                jdbc.update("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) SELECT 99462,'중복 조회',activity_started_at,activity_ended_at FROM generations WHERE id=?", generation)
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", memberships[0])
                query().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_SESSION_CONFLICT"))
            }
        }
    }
    given("본인 세션의 사전 출결 보고 묶음 수정") {
        val lateAndEarly = """{"types":["LATE","EARLY_LEAVE"],"reason":"처음 함께 제출"}"""
        val lateOnly = """{"types":["LATE"],"reason":"지각만 제출"}"""
        fun register() = mvc.perform(post("/api/attendance-reports")
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[0]}")
            .contentType("application/json").content(lateAndEarly))
            .andExpect(status().isOk).andReturn().response.contentAsString.let(json::readTree)
        fun edit(id: Long, payload: String, user: Int = 0) = mvc.perform(
            put("/api/attendance-reports/$id").header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[user]}")
                .contentType("application/json").content(payload),
        )

        then("복수 보고를 단일로 교체해 이전 조퇴가 감점 대상에서 빠지고 동일 요청은 기존 시각을 유지한다") {
            isolated {
                val registered = register()
                val reportId = registered.path("reportId").asLong()
                query().andExpect(status().isOk).andExpect(jsonPath("$.reportId").value(reportId))
                    .andExpect(jsonPath("$.types.length()").value(2))
                val amended = edit(reportId, lateOnly).andExpect(status().isOk)
                    .andExpect(jsonPath("$.reportId").value(reportId)).andReturn().response.contentAsString.let(json::readTree)
                val firstAt = Instant.parse(registered.path("submittedAt").asText())
                val finalAt = Instant.parse(amended.path("submittedAt").asText())
                check(finalAt.isAfter(firstAt))
                val after = snapshot()
                edit(reportId, lateOnly).andExpect(status().isOk)
                    .andExpect(jsonPath("$.submittedAt").value(finalAt.toString()))
                snapshot() shouldBe after
                query().andExpect(status().isOk)
                    .andExpect(jsonPath("$.type").value("LATE")).andExpect(jsonPath("$.types.length()").value(1))
                    .andExpect(jsonPath("$.submittedAt").value(finalAt.toString()))
                jdbc.queryForList(
                    "SELECT report_type FROM active_attendance_report_submissions WHERE session_id=? AND membership_id=?",
                    String::class.java, session, memberships[0],
                ) shouldBe listOf("LATE")
                jdbc.queryForObject(
                    "SELECT count(*) FROM attendance_report_submissions WHERE session_id=? AND membership_id=?",
                    Long::class.java, session, memberships[0],
                ) shouldBe 3L
            }
        }

        then("타인의 보고 ID는 숨기며 시작 정각 이후 또는 조기 마감 뒤에는 변경을 거절한다") {
            isolated {
                val reportId = register().path("reportId").asLong()
                edit(reportId, lateOnly, user = 1).andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_NOT_FOUND"))
                edit(reportId, """{"types":["ABSENT","LATE"],"reason":"잘못된 선택"}""")
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_ATTENDANCE_REPORT"))
                jdbc.update("UPDATE sessions SET attendance_closed_at=CURRENT_TIMESTAMP WHERE id=?", session)
                edit(reportId, lateOnly).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_UNAVAILABLE"))
                jdbc.update("UPDATE sessions SET attendance_closed_at=NULL, starts_at=CURRENT_TIMESTAMP WHERE id=?", session)
                edit(reportId, lateOnly).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("ATTENDANCE_REPORT_UNAVAILABLE"))
            }
        }

        then("홈이 다른 세션을 가리켜도 보고 ID에 연결된 원래 세션에서 수정한다") {
            isolated {
                val reportId = register().path("reportId").asLong()
                val today = LocalDate.now(zone).atStartOfDay(zone).toInstant()
                jdbc.update("UPDATE sessions SET starts_at=?,ends_at=? WHERE id=?",
                    Timestamp.from(today), Timestamp.from(today.plusSeconds(3600)), nextSession)
                query().andExpect(status().isOk).andExpect(jsonPath("$.types.length()").value(0))
                edit(reportId, lateOnly).andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(session))
                query().andExpect(status().isOk).andExpect(jsonPath("$.types.length()").value(0))
            }
        }

        then("결석 사유를 바꿔 최종 시각이 48시간 경계를 넘으면 예상 및 확정 감점이 바뀐다") {
            isolated {
                // REGULAR allows manual close after the pre-session score checks.
                jdbc.update(
                    "UPDATE sessions SET session_type='REGULAR', location_name='테스트 장소' WHERE id=?",
                    session,
                )
                val login = "report-edit-${UUID.randomUUID()}"
                jdbc.update("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH')", login)
                val staff = staffAuth.login(StaffLoginCommand(login, "test-password")).accessToken
                val route = "/api/admin/generations/$generation/sessions/$session/attendance"
                val startsAt = jdbc.queryForObject("SELECT starts_at FROM sessions WHERE id=?", Timestamp::class.java, session)!!.toInstant()
                report("ABSENT", "유효 시각", startsAt.minusSeconds(49L * 3600))
                val reportId = query().andExpect(status().isOk).andReturn().response.contentAsString
                    .let(json::readTree).path("reportId").asLong()
                // Establish an automatic absence; a manual ABSENT selection now has a fixed score.
                jdbc.update("""INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status)
                    VALUES (?,?,?,'ABSENT')""", generation, session, memberships[0])
                fun expectScore(delta: Int) = mvc.perform(get(route).header(HttpHeaders.AUTHORIZATION, "Bearer $staff"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items[0].scoreDelta").value(delta))
                expectScore(-12)
                edit(reportId, """{"types":["ABSENT"],"reason":"기한 뒤 수정"}""").andExpect(status().isOk)
                expectScore(-20)
                mvc.perform(post("$route/close").header(HttpHeaders.AUTHORIZATION, "Bearer $staff")).andExpect(status().isOk)
                jdbc.queryForObject(
                    "SELECT score_delta FROM attendance_records WHERE session_id=? AND membership_id=?",
                    Int::class.java, session, memberships[0],
                ) shouldBe -20
            }
        }

        then("구형 조회와 같은 요청도 다른 과거 활성 유형이 있으면 새 묶음으로 교체한다") {
            isolated {
                val oldAt = Instant.now().minusSeconds(120)
                report("EARLY_LEAVE", "이전 조퇴", oldAt.minusSeconds(1))
                report("THREE_HOUR_LATE", "지각만 제출", oldAt)
                val reportId = query().andExpect(status().isOk).andReturn().response.contentAsString
                    .let(json::readTree).path("reportId").asLong()
                val amended = edit(reportId, lateOnly).andExpect(status().isOk)
                    .andReturn().response.contentAsString.let(json::readTree)
                check(Instant.parse(amended.path("submittedAt").asText()).isAfter(oldAt))
                jdbc.queryForList(
                    "SELECT report_type FROM active_attendance_report_submissions WHERE session_id=? AND membership_id=?",
                    String::class.java, session, memberships[0],
                ) shouldBe listOf("LATE")
            }
        }

        then("구형 지각 보고의 활성 ID를 그대로 유지해 새 이력으로 수정한다") {
            isolated {
                report("ONE_HOUR_LATE", "과거 기록", Instant.now().minusSeconds(1))
                val reportId = query().andExpect(status().isOk).andExpect(jsonPath("$.types[0]").value("LATE"))
                    .andReturn().response.contentAsString.let(json::readTree).path("reportId").asLong()
                edit(reportId, lateOnly).andExpect(status().isOk).andExpect(jsonPath("$.reportId").value(reportId))
                query().andExpect(status().isOk).andExpect(jsonPath("$.reason").value("지각만 제출"))
                jdbc.queryForObject("SELECT report_type FROM attendance_report_submissions WHERE id=?", String::class.java, reportId) shouldBe "ONE_HOUR_LATE"
            }
        }
    }

    given("생성된 OpenAPI의 조회 계약") {
        then("GET은 사용자 인증과 오류를 명시하고 확장 응답과 수정 요청 경계를 명시한다") {
            val document = com.fasterxml.jackson.databind.json.JsonMapper.builder().build().readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk).andReturn().response.contentAsString)
            val putOperation = document.path("paths").path("/api/attendance-reports/{reportId}").path("put")
            putOperation.path("security").toString().contains("userBearerAuth") shouldBe true
            listOf("200", "400", "401", "403", "404", "409", "503").forEach { putOperation.path("responses").has(it) shouldBe true }
            val pathParam = putOperation.path("parameters").first { it.path("name").asText() == "reportId" }
            pathParam.path("required").asBoolean() shouldBe true
            val operation = document.path("paths").path(path).path("get")
            operation.path("security").toString().contains("userBearerAuth") shouldBe true
            listOf("200", "401", "403", "404", "409", "503").forEach { operation.path("responses").has(it) shouldBe true }
            operation.at("/responses/403/description").asText().contains("MEMBER_APPROVAL_REQUIRED") shouldBe true
            operation.at("/responses/503/description").asText().contains("ATTENDANCE_UNAVAILABLE") shouldBe true
            operation.at("/responses/200/content/application~1json/schema/\$ref").asText() shouldBe "#/components/schemas/CurrentWeekAttendanceReportResponse"
            val schema = document.path("components").path("schemas").path("CurrentWeekAttendanceReportResponse")
            schema.path("required").map { it.asText() }.toSet() shouldBe setOf("type", "reason", "reportId", "types", "submittedAt")
            listOf("type", "reason", "reportId", "submittedAt").forEach { field ->
                val property = schema.path("properties").path(field)
                check(property.path("nullable").asBoolean() || property.path("type").map { it.asText() }.contains("null") ||
                    property.path("oneOf").any { it.path("type").asText() == "null" }) { "Missing nullable schema for $field: $property" }
            }
            val typeProperty = schema.at("/properties/type")
            val enumSchema = typeProperty.takeIf { it.has("enum") }
                ?: typeProperty.path("oneOf").first { it.has("enum") }
            enumSchema.path("enum").map { it.asText() }.filter { it != "null" }.toSet() shouldBe setOf("LATE", "EARLY_LEAVE", "ABSENT")
        }
    }
})
