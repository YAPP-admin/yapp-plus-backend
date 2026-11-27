package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceReportSelection
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.application.CurrentWeekAttendanceSnapshot
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.SessionPersistenceException
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.time.LocalDate

internal class AttendanceReportTargetErrorMappingTest : FunSpec({
    test("홈 세션 조회 저장소 오류는 보고 저장소 오류로 변환해 계층 밖에 노출하지 않는다") {
        val jdbc = JdbcTemplate()
        val selectorPort = object : CurrentWeekSessionQueryPort {
            override fun findActiveGenerationIds(onDate: LocalDate): List<GenerationId> =
                throw SessionPersistenceException(IllegalStateException("query unavailable"))
            override fun findActiveSessions(generationId: GenerationId, startsAtInclusive: Instant, startsAtExclusive: Instant): List<GenerationSession> = error("조회하지 않음")
            override fun findNextSession(generationId: GenerationId, notBefore: Instant): GenerationSession? = error("조회하지 않음")
            override fun findAttendance(userId: UserId, generationId: GenerationId, sessionId: SessionId): CurrentWeekAttendanceSnapshot = error("조회하지 않음")
        }
        val adapter = PostgresAttendanceReportCommandAdapter(
            jdbc, AttendanceReportTimeSource { Instant.parse("2026-11-25T11:00:00Z") },
            PostgresAttendanceReportBundleWriter(jdbc, PostgresAttendanceEventAdapter(jdbc)), selectorPort,
        )
        shouldThrow<AttendancePersistenceException> {
            adapter.submit(UserId(7), AttendanceReportSelection.of(listOf(AttendanceReportType.LATE), "보고"))
        }
    }
})
