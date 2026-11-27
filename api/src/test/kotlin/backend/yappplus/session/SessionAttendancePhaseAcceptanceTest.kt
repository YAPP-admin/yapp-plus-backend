package backend.yappplus.session

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import com.fasterxml.jackson.databind.JsonNode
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes=[YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class SessionAttendancePhaseAcceptanceTest @Autowired constructor(
    mvc:MockMvc,jdbc:JdbcTemplate,staffAuth:StaffAuthenticationService,
):BehaviorSpec({
    val mapper=JsonMapper.builder().build()
    fun withSession(type:SessionType,ended:Boolean=false,action:(PhaseFixture)->Unit) {
        val seq=phaseSequence.incrementAndGet()
        val date=LocalDate.of(if(ended)2000 else 2900,1,1).plusDays(seq*14L)
        val at=date.atTime(14,0).toInstant(ZoneOffset.UTC)
        val generation=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'마감 조회 검증',?,?) RETURNING id",
            Long::class.java,915200+seq,date,date.plusDays(1))!!
        val session=jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'마감 조회 검증',?,?,?,?) RETURNING id",
            Long::class.java,generation,type.name,Timestamp.from(at),Timestamp.from(at.plusSeconds(14400)),if(type==SessionType.REGULAR)"장소"else null)!!
        val login="phase-${UUID.randomUUID()}"
        val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('phase-test',gen_salt('bf',12))) RETURNING id",Long::class.java,login)!!
        try {
            val token=staffAuth.login(StaffLoginCommand(login,"phase-test")).accessToken
            action(PhaseFixture(generation,session,token))
        } finally {
            jdbc.update("DELETE FROM attendance_records WHERE session_id=?",session)
            jdbc.update("DELETE FROM sessions WHERE id=?",session)
            jdbc.update("DELETE FROM generations WHERE id=?",generation)
            jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?",staff)
            jdbc.update("DELETE FROM staff WHERE id=?",staff)
        }
    }
    fun stored(f:PhaseFixture)=jdbc.queryForObject("SELECT attendance_closed_at FROM sessions WHERE id=?",Timestamp::class.java,f.session)?.toInstant()
    fun dbNow()=jdbc.queryForObject("SELECT clock_timestamp()",Timestamp::class.java)!!.toInstant()
    fun list(f:PhaseFixture):JsonNode {
        val response=mvc.perform(get("/api/admin/generations/${f.generation}/sessions").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.token}"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return mapper.readTree(response)["sessions"][0]
    }
    fun assertPhase(f:PhaseFixture,phase:String,at:Instant?) {
        val item=list(f)
        item["sessionId"].asLong() shouldBe f.session
        item["attendancePhase"].asText() shouldBe phase
        item.has("attendanceClosedAt") shouldBe true
        if(at==null)item["attendanceClosedAt"].isNull shouldBe true
        else Instant.parse(item["attendanceClosedAt"].asText()) shouldBe at
        // No code/players exist: a manual close does not itself change the start-summary rule.
        item["attendanceSummary"]["status"].asText() shouldBe "NOT_STARTED"
        stored(f) shouldBe at
    }
    fun close(f:PhaseFixture)=mvc.perform(post("${f.attendance}/close").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.token}"))
        .andExpect(status().isOk)
    fun cancel(f:PhaseFixture)=mvc.perform(post("${f.attendance}/close/cancel").header(HttpHeaders.AUTHORIZATION,"Bearer ${f.token}"))
        .andExpect(status().isOk)

    SessionType.entries.forEach { type ->
        given("$type 세션의 종료 전 마감 요청") {
            then("TEAM은 열린 상태를 유지하고 REGULAR는 마감과 재개 시각을 반영한다") {
                withSession(type) { f ->
                    assertPhase(f,"OPEN",null)
                    if (type == SessionType.TEAM) {
                        mvc.perform(post("${f.attendance}/close").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.token}"))
                            .andExpect(status().isConflict)
                        assertPhase(f, "OPEN", null)
                        return@withSession
                    }
                    val before=dbNow();close(f);val first=requireNotNull(stored(f));val after=dbNow()
                    check(first>=before && first<=after)
                    assertPhase(f,"CLOSED",first)
                    close(f);assertPhase(f,"CLOSED",first)
                    cancel(f);assertPhase(f,"OPEN",null)
                    val beforeReclose=dbNow();close(f);val second=requireNotNull(stored(f));val afterReclose=dbNow()
                    check(second>=beforeReclose && second<=afterReclose && second>first)
                    assertPhase(f,"CLOSED",second)
                }
            }
        }
        given("이미 종료된 $type 세션") {
            then("기존 정책상 취소가 무효이면 마감 상태와 최초 시각을 유지한다") {
                withSession(type,true) { f ->
                    assertPhase(f,"OPEN",null)
                    close(f);val at=requireNotNull(stored(f));assertPhase(f,"CLOSED",at)
                    cancel(f);assertPhase(f,"CLOSED",at)
                }
            }
        }
    }
})
private data class PhaseFixture(val generation:Long,val session:Long,val token:String) {
    val attendance get()="/api/admin/generations/$generation/sessions/$session/attendance"
}
private val phaseSequence=AtomicInteger()
