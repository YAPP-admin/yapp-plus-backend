package backend.yappplus.session

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "ENVIRONMENT=dev", "DEV_QA_CURRENT_WEEK_SESSION_ID=90162",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, HomeSelectionClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class HomeSessionSelectionAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val transactions: PlatformTransactionManager,
    private val clock: HomeSelectionClock,
) : BehaviorSpec({
    fun isolated(test: (Long, Long, String) -> Unit) = TransactionTemplate(transactions).executeWithoutResult { tx ->
        try {
            clock.now = Instant.parse("2026-11-25T11:30:00Z")
            val suffix = UUID.randomUUID().toString()
            val gen = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (90173,'홈 조회','2026-11-01','2026-12-31') RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('조회 회원',?,'GOOGLE',?) RETURNING id", Long::class.java,
                "+8210" + suffix.filter(Char::isDigit).take(8).padEnd(8, '0'), "home-$suffix")!!
            val member = jdbc.queryForObject("INSERT INTO members(user_id,review_status) VALUES (?,'PENDING') RETURNING id", Long::class.java, user)!!
            val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,member_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?, ?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java,user,member,gen)!!
            val token = "home-$suffix"
            fun hash(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
            jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(),user,hash(token),hash("refresh-$suffix"),Timestamp.from(clock.now.plusSeconds(14 * 86400)),Timestamp.from(clock.now.plusSeconds(30 * 86400)))
            test(gen, membership, token)
        } finally { clock.now = Instant.parse("2026-11-25T11:30:00Z"); tx.setRollbackOnly() }
    }
    fun session(gen: Long, name: String, start: String, end: String, type: String = "REGULAR"): Long = jdbc.queryForObject(
        "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,?,?,?,?,?) RETURNING id", Long::class.java,
        gen,name,type,Timestamp.from(Instant.parse(start)),Timestamp.from(Instant.parse(end)), "장소".takeIf { type == "REGULAR" })!!
    fun request(token: String) = mvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))

    given("환경 설정에 의존하지 않는 평일 홈 일정") {
        then("평일 진행 중·예정·종료 우선순위와 자정 전환을 실제 HTTP에서 반환한다") {
            isolated { gen, _, token ->
                val ended = session(gen,"오늘 종료","2026-11-25T08:00:00Z","2026-11-25T09:00:00Z")
                val ongoing = session(gen,"오늘 진행","2026-11-25T11:00:00Z","2026-11-25T12:00:00Z")
                val upcoming = session(gen,"오늘 예정","2026-11-25T12:00:00Z","2026-11-25T13:00:00Z", "TEAM")
                val midnight = session(gen,"다음날 정각","2026-11-25T15:00:00Z","2026-11-25T16:00:00Z")
                session(gen,"토요일","2026-11-28T05:00:00Z","2026-11-28T09:00:00Z")
                mvc.perform(get("/api/sessions/current-week")).andExpect(status().isUnauthorized)
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(ongoing))
                    .andExpect(jsonPath("$.session.attendanceStatus").value("AVAILABLE"))
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=?",ongoing)
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(upcoming))
                    .andExpect(jsonPath("$.session.type").value("TEAM"))
                clock.now = Instant.parse("2026-11-25T13:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(upcoming))
                    .andExpect(jsonPath("$.session.attendanceStatus").value("NOT_OPEN"))
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=?",upcoming)
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(ended))
                clock.now = Instant.parse("2026-11-25T15:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(midnight))
                    .andExpect(jsonPath("$.session.date").value("2026-11-26"))
            }
        }
        then("같은 시각의 평일 예정은 작은 ID를 선택하고 시작 정각부터 큰 ID의 진행 세션을 선택한다") {
            isolated { gen, _, token ->
                val first = session(gen,"첫 후보","2026-11-25T12:00:00Z","2026-11-25T13:00:00Z")
                val second = session(gen,"두번째 후보","2026-11-25T12:00:00Z","2026-11-25T13:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(first))
                clock.now = Instant.parse("2026-11-25T12:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(second))
            }
        }
        then("오늘 없으면 삭제·다른 기수·과거를 제외하고 다음 주 이후 세션도 조회한다") {
            isolated { gen, _, token ->
                session(gen,"과거","2026-11-24T11:00:00Z","2026-11-24T12:00:00Z")
                val deleted = session(gen,"삭제된 오늘","2026-11-25T11:00:00Z","2026-11-25T12:00:00Z")
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=?",deleted)
                val other = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (90174,'다른 기수','2025-01-01','2025-06-30') RETURNING id", Long::class.java)!!
                session(other,"다른 기수 오늘","2026-11-25T11:00:00Z","2026-11-25T12:00:00Z")
                val next = session(gen,"다음 주 화요일","2026-12-01T11:00:00Z","2026-12-01T12:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(next))
                    .andExpect(jsonPath("$.weekStartDate").value("2026-11-22"))
                    .andExpect(jsonPath("$.weekEndDate").value("2026-11-28"))
                    .andExpect(jsonPath("$.session.date").value("2026-12-01"))
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=?",next)
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session").value(null as String?))
            }
        }
        then("오늘 세션 선택 뒤에도 현재 PLAYER와 본인 체크인 우선순위를 유지한다") {
            isolated { gen, membership, token ->
                val current = session(gen,"오늘 출석","2026-11-25T11:00:00Z","2026-11-25T12:00:00Z")
                jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method) VALUES (?,?,?,'PRESENT',?,'CODE')",
                    gen,current,membership,Timestamp.from(clock.now))
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("CHECKED_IN"))
                clock.now = Instant.parse("2026-11-25T12:00:00Z")
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("CHECKED_IN"))
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?",membership)
                request(token).andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("NOT_ELIGIBLE"))
            }
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class HomeSelectionClockConfiguration {
    @Bean @Primary fun homeClock() = HomeSelectionClock()
}
internal class HomeSelectionClock : Clock() {
    var now: Instant = Instant.parse("2026-11-25T11:30:00Z")
    override fun instant() = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
