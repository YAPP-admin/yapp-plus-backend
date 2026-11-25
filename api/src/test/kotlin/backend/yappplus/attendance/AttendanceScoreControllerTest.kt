package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceScoreQueryPort
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceScoreQueryService
import backend.yappplus.attendance.application.AttendanceScoreSession
import backend.yappplus.attendance.application.AttendanceScoreSnapshot
import backend.yappplus.auth.UserAuthenticationFilter
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.user.UserId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@WebMvcTest(controllers = [AttendanceScoreController::class])
@Import(AttendanceScoreControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AttendanceScoreControllerTest @Autowired constructor(
    private val mvc: MockMvc,
    private val port: MutableAttendanceScorePort,
) : FunSpec({
    beforeTest {
        port.snapshot = AttendanceScoreSnapshot(listOf(29), true, emptyList())
        port.failure = null
    }

    test("인증된 PLAYER에게 현재 기수 점수와 네 횟수를 반환한다") {
        val start = Instant.parse("2026-10-17T05:00:00Z")
        val end = start.plusSeconds(14400)
        port.snapshot = AttendanceScoreSnapshot(listOf(29), true, listOf(
            AttendanceScoreSession(AttendanceScoreInput(start, end, AttendancePresenceStatus.LATE_ONE_HOUR,
                start.plusSeconds(60), end.minusSeconds(10801), closed = true,
                staffOverrideStatus = AttendancePresenceStatus.LATE_ONE_HOUR), -24),
        ))
        mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.generationId").value(29))
            .andExpect(jsonPath("$.totalScore").value(76))
            .andExpect(jsonPath("$.attendanceCount").value(1))
            .andExpect(jsonPath("$.lateCount").value(1))
            .andExpect(jsonPath("$.absentCount").value(0))
            .andExpect(jsonPath("$.earlyLeaveCount").value(1))
    }

    test("토큰이 없으면 401을 반환한다") {
        mvc.perform(get("/api/attendance-scores/me"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }

    test("PLAYER가 아니면 403을 반환한다") {
        port.snapshot = AttendanceScoreSnapshot(listOf(29), false, emptyList())
        mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("ATTENDANCE_SCORE_NOT_ELIGIBLE"))
    }

    test("현재 기수가 없으면 404를 반환한다") {
        port.snapshot = AttendanceScoreSnapshot(emptyList(), false, emptyList())
        mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("CURRENT_GENERATION_NOT_FOUND"))
    }

    test("활동 기수가 중복되면 409를 반환한다") {
        port.snapshot = AttendanceScoreSnapshot(listOf(29, 30), false, emptyList())
        mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ACTIVE_GENERATION_CONFLICT"))
    }

    test("확정 점수가 누락되면 내부 값을 숨긴 500을 반환한다") {
        val start = Instant.parse("2026-10-17T05:00:00Z")
        port.snapshot = AttendanceScoreSnapshot(listOf(29), true, listOf(
            AttendanceScoreSession(AttendanceScoreInput(start, start.plusSeconds(14400), AttendancePresenceStatus.ABSENT,
                null, null, closed = true), null),
        ))
        mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("ATTENDANCE_SCORE_INCONSISTENT"))
    }

    test("저장소 오류도 내부 원인을 숨긴 500을 반환한다") {
        port.failure = AttendancePersistenceException(IllegalStateException("private database detail"))
        val body = mvc.perform(get("/api/attendance-scores/me").header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("ATTENDANCE_SCORE_INCONSISTENT"))
            .andReturn().response.contentAsString
        check("private database detail" !in body)
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AttendanceScoreControllerTestConfiguration {
    @Bean fun port() = MutableAttendanceScorePort()
    @Bean fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC)
    @Bean fun service(port: MutableAttendanceScorePort, clock: Clock) = AttendanceScoreQueryService(port, clock)
    @Bean fun authenticationPort() = AccessTokenAuthenticationPort { token, _ -> UserId(7).takeIf { token == "valid-token" } }
    @Bean fun userAuthenticationFilter(port: AccessTokenAuthenticationPort, clock: Clock) = UserAuthenticationFilter(port, clock, backend.yappplus.user.application.MemberApprovalAccessService { backend.yappplus.user.MemberReviewStatus.APPROVED })
}

internal class MutableAttendanceScorePort : AttendanceScoreQueryPort {
    var snapshot = AttendanceScoreSnapshot(listOf(29), true, emptyList())
    var failure: RuntimeException? = null
    override fun load(userId: UserId, date: LocalDate): AttendanceScoreSnapshot {
        failure?.let { throw it }
        return snapshot
    }
}
