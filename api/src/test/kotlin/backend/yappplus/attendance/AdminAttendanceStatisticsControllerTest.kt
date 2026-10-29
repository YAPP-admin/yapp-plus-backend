package backend.yappplus.attendance

import backend.yappplus.attendance.application.AdminAttendanceStatisticsGenerationNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMember
import backend.yappplus.attendance.application.AdminAttendanceStatisticsMembershipNotFoundException
import backend.yappplus.attendance.application.AdminAttendanceStatisticsQueryPort
import backend.yappplus.attendance.application.AdminAttendanceStatisticsService
import backend.yappplus.attendance.application.AdminConfirmedAttendanceSession
import backend.yappplus.attendance.application.AdminConfirmedAttendanceSnapshot
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.staff.StaffAuthenticationFilter
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.user.Position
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
import java.time.Instant

@WebMvcTest(controllers = [AdminAttendanceStatisticsController::class])
@Import(AdminAttendanceStatisticsControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminAttendanceStatisticsControllerTest @Autowired constructor(
    private val mvc: MockMvc,
    private val port: MutableAdminAttendanceStatisticsPort,
) : FunSpec({
    beforeTest {
        val start = Instant.parse("2026-10-17T05:00:00Z")
        port.failure = null
        port.members = listOf(AdminAttendanceStatisticsMember(7, "통계 회원", Position.PM, 29,
            AdminConfirmedAttendanceSnapshot(true, listOf(AdminConfirmedAttendanceSession(3, "정기 세션", start,
                AttendanceScoreInput(start, start.plusSeconds(14400), AttendancePresenceStatus.ABSENT,
                    null, null, closed = true), -20)))))
    }

    test("Staff가 기수 통계와 회원별 결석 감점을 조회한다") {
        mvc.perform(get("/api/admin/generations/29/attendance-statistics").param("position", "PM")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].membershipId").value(7))
            .andExpect(jsonPath("$.items[0].totalScore").value(80))
            .andExpect(jsonPath("$.items[0].absentCount").value(1))
        mvc.perform(get("/api/admin/generations/29/memberships/7/attendance-statistics")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.deductions[0].sessionName").value("정기 세션"))
            .andExpect(jsonPath("$.deductions[0].status").value("ABSENT"))
            .andExpect(jsonPath("$.deductions[0].delta").value(-20))
            .andExpect(jsonPath("$.deductions[0].checkedInAt").value(org.hamcrest.Matchers.nullValue()))
    }

    test("Staff 인증 없이 통계를 조회하면 401이다") {
        mvc.perform(get("/api/admin/generations/29/attendance-statistics"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("STAFF_AUTHENTICATION_FAILED"))
    }

    test("잘못된 Position과 없는 기수·소속을 구분한다") {
        mvc.perform(get("/api/admin/generations/29/attendance-statistics").param("position", "UNKNOWN")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        port.failure = AdminAttendanceStatisticsGenerationNotFoundException()
        mvc.perform(get("/api/admin/generations/99/attendance-statistics")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("GENERATION_NOT_FOUND"))
        port.failure = AdminAttendanceStatisticsMembershipNotFoundException()
        mvc.perform(get("/api/admin/generations/29/memberships/999/attendance-statistics")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("MEMBERSHIP_NOT_FOUND"))
    }

    test("확정 점수 불일치를 500으로 반환한다") {
        port.failure = AttendanceScoreInconsistentException()
        mvc.perform(get("/api/admin/generations/29/attendance-statistics")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("ATTENDANCE_SCORE_INCONSISTENT"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class AdminAttendanceStatisticsControllerTestConfiguration {
    @Bean fun port() = MutableAdminAttendanceStatisticsPort()
    @Bean fun service(port: MutableAdminAttendanceStatisticsPort) = AdminAttendanceStatisticsService(port)
    @Bean fun authenticationPort(): StaffAccessTokenAuthenticationPort =
        StaffAccessTokenAuthenticationPort { token -> StaffId(2).takeIf { token == "valid-token" } }
    @Bean fun filter(port: StaffAccessTokenAuthenticationPort) = StaffAuthenticationFilter(port)
}

internal class MutableAdminAttendanceStatisticsPort : AdminAttendanceStatisticsQueryPort {
    var members = emptyList<AdminAttendanceStatisticsMember>()
    var failure: RuntimeException? = null
    override fun list(generationId: Long, position: Position?): List<AdminAttendanceStatisticsMember> {
        failure?.let { throw it }
        return members.filter { position == null || it.position == position }
    }
    override fun detail(generationId: Long, membershipId: Long): AdminAttendanceStatisticsMember {
        failure?.let { throw it }
        return members.single { it.membershipId == membershipId }
    }
}
