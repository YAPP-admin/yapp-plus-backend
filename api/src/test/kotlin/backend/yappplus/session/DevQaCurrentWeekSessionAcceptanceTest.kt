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
import java.time.*

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "ENVIRONMENT=dev", "DEV_QA_CURRENT_WEEK_SESSION_ID=90162",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, DevQaClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class DevQaCurrentWeekSessionAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val transactions: PlatformTransactionManager,
    private val clock: DevQaClock,
) : BehaviorSpec({
    given("dev의 수요일 QA 세션과 같은 주 토요일 세션이 함께 있으면") {
        then("오늘의 지정 세션만 선택하고 잘못된 대상과 종료 정각에는 기존 조회로 돌아간다") {
            TransactionTemplate(transactions).executeWithoutResult { tx ->
                try {
                    clock.now = Instant.parse("2026-11-25T11:30:00Z")
                    val gen = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (90162,'QA 기수','2026-11-01','2026-12-31') RETURNING id", Long::class.java)!!
                    val other = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (90161,'과거 기수','2025-01-01','2025-06-30') RETURNING id", Long::class.java)!!
                    val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('QA 회원','+821099990162','APPLE','qa-current-week-162') RETURNING id", Long::class.java)!!
                    val member = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java,user,gen)!!
                    jdbc.update("INSERT INTO sessions(id,generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (90162,?,'당일 QA','REGULAR','2026-11-25 11:00:00+00','2026-11-25 12:00:00+00','장소')",gen)
                    val sat = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'토요일','REGULAR','2026-11-28 05:00:00+00','2026-11-28 09:00:00+00','장소') RETURNING id",Long::class.java,gen)!!
                    val hash = MessageDigest.getInstance("SHA-256").digest("qa-current-week-token".toByteArray()).joinToString("") { "%02x".format(it) }
                    jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (gen_random_uuid(),?,?,?,'2026-11-25 15:00:00+00','2026-11-25 16:00:00+00')",user,hash,hash)
                    fun request() = mvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION,"Bearer qa-current-week-token"))
                    mvc.perform(get("/api/sessions/current-week")).andExpect(status().isUnauthorized)
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(90162))
                        .andExpect(jsonPath("$.session.date").value("2026-11-25"))
                        .andExpect(jsonPath("$.session.attendanceStatus").value("AVAILABLE"))
                    jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=90162")
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(sat))
                    jdbc.update("UPDATE sessions SET deleted_at=NULL,generation_id=? WHERE id=90162",other)
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(sat))
                    jdbc.update("UPDATE sessions SET generation_id=?,starts_at='2026-11-24 11:00:00+00',ends_at='2026-11-24 12:00:00+00' WHERE id=90162",gen)
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(sat))
                    jdbc.update("UPDATE sessions SET starts_at='2026-11-25 11:00:00+00',ends_at='2026-11-25 12:00:00+00',id=90163 WHERE id=90162")
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(sat))
                    jdbc.update("UPDATE sessions SET id=90162 WHERE id=90163")
                    jdbc.update("UPDATE memberships SET status='OB',status_changed_at=now() WHERE id=?",member)
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("NOT_ELIGIBLE"))
                    jdbc.update("UPDATE memberships SET status='PLAYER',status_changed_at=now() WHERE id=?",member)
                    jdbc.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method) VALUES (?,90162,?,'PRESENT','2026-11-25 11:01:00+00','CODE')",gen,member)
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("CHECKED_IN"))
                    clock.now = Instant.parse("2026-11-25T12:00:00Z")
                    request().andExpect(status().isOk).andExpect(jsonPath("$.session.sessionId").value(sat))
                } finally { tx.setRollbackOnly() }
            }
        }
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class DevQaClockConfiguration {
    @Bean @Primary fun qaClock() = DevQaClock()
}
internal class DevQaClock : Clock() {
    var now: Instant = Instant.parse("2026-11-25T11:30:00Z")
    override fun instant() = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
